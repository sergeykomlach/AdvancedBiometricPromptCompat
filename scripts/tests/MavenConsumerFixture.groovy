import groovy.json.JsonOutput
import groovy.json.JsonSlurper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Contracts shared by the unsigned stage and the independent Maven consumers. */
class MavenConsumerFixture {
    static final String GROUP = 'dev.skomlach'
    // GroovyClassLoader.parseClass(File) records the fixture file as its code source.
    private static final Map PAYLOAD = new JsonSlurper().parse(new File(
            new File(MavenConsumerFixture.protectionDomain.codeSource.location.toURI()).parentFile, 'mobile-payload.json'))
    static final Map<String, List<String>> DEPENDENCIES = PAYLOAD.mavenDependencies.asImmutable()
    static final Set<String> ALL_MODULES = DEPENDENCIES.keySet()
    private static final List<String> ARTIFACT_SUFFIXES = ['.pom', '.aar', '-sources.jar', '-javadoc.jar']
    private static final String MANIFEST = 'candidate-integrity.json'
    private static final String SHERPA_MODEL = PAYLOAD.sherpaModel
    private static final String FACE_TF_ASSETS = PAYLOAD.faceDir
    private static final Map<String, String> FACE_TF_HASHES = PAYLOAD.faceAssets
    private static final Set<String> RETIRED_FACE_TF_MODELS = PAYLOAD.retiredFace as Set
    private static final String SOTER_LICENSE = 'TENCENT-SOTER-2.2.3-LICENSE.txt'
    private static final String SOTER_LICENSE_HASH = 'd9dec48dc571ae98138b73f2c5e829235f0672cc5c753b6bb782cfd8553e9f3e'
    private static final String SOTER_JAR_HASH = '97f8b8008d0d83a3523109dd6dcd11919c5540fca60107f97d38bb8c8564af69'
    private static final String HUAWEI_JAR_HASH = '852697c5f7189d681b24cb0e11e94e91e3956aae42ad1f038199008e1868cc10'
    // AGP 8.13.2 syncLibJars rewrites ZIP headers. All six class files match the original JAR.
    private static final String HUAWEI_REPACKED_JAR_HASH = 'b38b94b4ba31f9c44ddeeca6d134670e50ff8794098d508d0034420374d442d6'
    private static final List<String> ARM_ABIS = PAYLOAD.arm
    private static final List<String> SHERPA_ABIS = ARM_ABIS + PAYLOAD.additionalSherpaAbis
    private static final List<String> SHERPA_LIBS = PAYLOAD.sherpa
    private static final List<String> ZK_LIBS = PAYLOAD.zkfinger
    private static final List<String> BUILD_INPUTS = ['.gitattributes', 'build.gradle', 'settings.gradle', 'gradle.properties', 'gradle',
            'gradlew', 'gradlew.bat', 'scripts/vendor-sdks.gradle', 'biometric-zkfinger/runtime.gradle',
            'biometric-zkfinger/zkfinger10_16kb.properties', 'biometric-zkfinger/src/fork16k/res',
            'scripts/vendor-sdk-checksums.properties',
            'scripts/publish-mavencentral.gradle', 'scripts/publish-release.gradle', 'docs/publishing/JAVADOC-README.md']

    static String sourceFingerprint(File checkout, Set<String> modules, String variant = 'release') {
        if (!(variant in ['debug', 'release'])) throw new IllegalArgumentException('Invalid source variant')
        Path root = checkout.toPath().toRealPath()
        // Compile-only OEM stubs affect biometric bytecode but must not ship with the mobile AARs.
        def sources = modules.contains('biometric') ? modules + ['biometric-api'] : modules
        def inputs = BUILD_INPUTS + sources.collectMany { module ->
            def files = new File(checkout, module).listFiles()?.findAll { it.name.endsWith('.pro') } ?: []
            (['build.gradle', 'src/main', "src/$variant".toString(), 'libs', 'README.md', 'THIRD_PARTY_NOTICES.md',
              'third-party-licenses'] + files*.name).collect { "$module/$it".toString() }
        }
        Map<String, File> files = new TreeMap<>()
        inputs.each { input ->
            Path path = root.resolve(input)
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                Files.walk(path).withCloseable { entries ->
                    entries.filter { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.forEach { candidate ->
                        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                            throw new IllegalStateException("Release source input is not a regular file: $candidate")
                        }
                        files[root.relativize(candidate).toString().replace(File.separator, '/')] = candidate.toFile()
                    }
                }
            }
        }
        def digest = MessageDigest.getInstance('SHA-256')
        files.each { path, file ->
            digest.update(path.getBytes('UTF-8'))
            digest.update((byte) 0)
            digest.update(sha256(file).getBytes('US-ASCII'))
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    static Set<String> mobileModules(boolean vendor) {
        def modules = ['common', 'biometric', 'biometric-ktx', 'biometric-bridge', 'biometric-compose',
                       'biometric-custom-face-tf', 'biometric-custom-voice', 'biometric-custom-behavior']
        if (vendor) modules += ['biometric-zkfinger', 'biometric-sherpa-onnx']
        return modules.toSet()
    }

    static File mobileRepository(File checkout, String variant, String version, boolean vendor) {
        if (!(variant in ['debug', 'release'])) throw new IllegalArgumentException('Invalid mobile variant')
        def base = new File(checkout, "build/mobile-$variant")
        def marker = new File(base, 'current.txt')
        def id = marker.isFile() ? marker.text.trim() : ''
        if (!(id ==~ /candidate-[a-f0-9-]{36}/)) throw new IllegalStateException("Stage mobile $variant first")
        def modules = mobileModules(vendor)
        return verify(new File(base, id), version, modules, variant + ':' + sourceFingerprint(checkout, modules, variant), true)
    }

    static File stage(File base, String version, Set<String> modules, String source, boolean mobile = false, Closure populate) {
        Set<String> expected = artifactPaths(version, modules, mobile)
        Path parent = Files.createDirectories(base.toPath()).toRealPath()
        String id = UUID.randomUUID().toString()
        Path pending = Files.createDirectory(parent.resolve(".pending-$id"))
        Path candidate = parent.resolve("candidate-$id")
        try {
            populate(pending.toFile())
            requireFiles(pending, expected)
            def checksums = expected.collectEntries { path -> [(path): sha256(pending.resolve(path).toFile())] }
            Files.writeString(pending.resolve(MANIFEST), JsonOutput.prettyPrint(JsonOutput.toJson([
                    format: 2, candidate: candidate.fileName.toString(), version: version,
                    source: source, sha256: checksums
            ])))
            // A failed copy or validation never exposes a partial candidate. Both paths share a parent.
            assert pending.parent == parent && candidate.parent == parent
            Files.move(pending, candidate, StandardCopyOption.ATOMIC_MOVE)
            return candidate.toFile()
        } finally {
            if (Files.isDirectory(pending, LinkOption.NOFOLLOW_LINKS)) {
                assert pending.parent == parent && pending.fileName.toString() == ".pending-$id"
                Files.walk(pending).withCloseable { entries ->
                    entries.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
                }
            }
        }
    }

    static File verify(File directory, String version, Set<String> modules, String source, boolean mobile = false) {
        Set<String> expected = artifactPaths(version, modules, mobile)
        if (!directory.isAbsolute() || !directory.isDirectory()) {
            throw new IllegalArgumentException('Set mavenConsumerRepository to the absolute path of a staged candidate.')
        }
        Path repo = directory.toPath().toRealPath()
        Path manifest = repo.resolve(MANIFEST)
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) || Files.size(manifest) > 16384) {
            throw new IllegalStateException("Missing or invalid $MANIFEST in $repo. Stage a fresh candidate first.")
        }
        def data = new JsonSlurper().parse(manifest.toFile(), 'UTF-8')
        if (!(data instanceof Map) || data.format != 2 || data.candidate != repo.fileName.toString() ||
                data.version != version || !(data.sha256 instanceof Map) || data.sha256.keySet() != expected) {
            throw new IllegalStateException("Candidate manifest does not match the requested version and module set in $repo")
        }
        if (data.source != source) {
            throw new IllegalStateException("Candidate source fingerprint does not match this checkout: $repo")
        }
        requireFiles(repo, expected + MANIFEST)
        expected.each { path ->
            if (data.sha256[path] != sha256(repo.resolve(path).toFile())) {
                throw new IllegalStateException("SHA-256 mismatch for $path in $repo")
            }
        }
        return repo.toFile()
    }

    static Map<String, File> copyPublication(File repository, String module, String version,
                                            File pom, Collection artifacts) {
        Map<String, File> inputs = publicationInputs(module, pom, artifacts)
        return ARTIFACT_SUFFIXES.collectEntries { suffix ->
            def destination = new File(repository, artifactPath(module, version, suffix)).toPath()
            Files.createDirectories(destination.parent)
            Files.copy(inputs[suffix].toPath(), destination)
            [(suffix): destination.toFile()]
        }
    }

    static void verifyPublication(File repository, String module, String version, File pom, Collection artifacts) {
        def inputs = publicationInputs(module, pom, artifacts)
        inputs.each { suffix, file ->
            def path = artifactPath(module, version, suffix)
            if (!file.isFile() || sha256(file) != sha256(new File(repository, path))) {
                throw new IllegalStateException("Publication input differs from validated candidate: $path")
            }
        }
        if (module == 'biometric-custom-face-tf') {
            new ZipFile(inputs['.aar']).withCloseable { verifyFaceTfAssets(it, false) }
        }
        if (module == 'biometric') {
            new ZipFile(inputs['.aar']).withCloseable { verifyBiometricCore(it) }
        }
    }

    private static Map<String, File> publicationInputs(String module, File pom, Collection artifacts) {
        Map<String, File> inputs = ['.pom': pom]
        artifacts.each { artifact ->
            String suffix = (artifact.classifier ? "-${artifact.classifier}" : '') + ".${artifact.extension}"
            if (inputs.put(suffix, artifact.file) != null) {
                throw new IllegalStateException("Duplicate publication artifact for $module$suffix")
            }
        }
        if (inputs.keySet() != ARTIFACT_SUFFIXES.toSet()) {
            throw new IllegalStateException("Unexpected publication artifact set for $module")
        }
        return inputs
    }

    private static Set<String> artifactPaths(String version, Set<String> modules, boolean mobile = false) {
        def allowed = mobile ? mobileModules(true) : ALL_MODULES
        if (!(version ==~ /[A-Za-z0-9][A-Za-z0-9._-]*/) || modules.empty || !allowed.containsAll(modules)) {
            throw new IllegalArgumentException('Invalid Maven fixture version or module set')
        }
        def suffixes = mobile ? ['.aar', '.pom'] : ARTIFACT_SUFFIXES
        return modules.sort().collectMany { module -> suffixes.collect { suffix ->
            artifactPath(module, version, suffix)
        } }.toSet()
    }

    private static String artifactPath(String module, String version, String suffix) {
        return "${GROUP.replace('.', '/')}/$module/$version/$module-$version$suffix"
    }

    private static void requireFiles(Path directory, Set<String> expected, String description = 'Maven candidate') {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("Missing or invalid $description directory: $directory")
        }
        Set<String> actual = [] as Set
        Files.walk(directory).withCloseable { entries ->
            entries.filter { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.forEach { path ->
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) == 0) {
                    throw new IllegalStateException("Expected a nonempty regular file at $path")
                }
                actual.add(directory.relativize(path).toString().replace(File.separator, '/'))
            }
        }
        if (actual != expected) {
            throw new IllegalStateException("Incomplete or unexpected $description files in $directory. " +
                    "Missing: ${expected - actual}; unexpected: ${actual - expected}")
        }
    }

    static void verifyHookProbe(ZipFile aar) {
        SHERPA_ABIS.each { abi ->
            String name = "jni/$abi/libabpc_hookprobe.so"
            if (!(aar.getEntry(name)?.size > 0)) {
                throw new IllegalStateException("Missing or empty $name in ${aar.name}")
            }
        }
    }

    static void verifyFaceTfAssets(ZipFile archive, boolean requireUncompressedModels) {
        Map<String, ZipEntry> assets = [:]
        archive.entries().each { entry ->
            String path = entry.name
            String fileName = path.substring(path.lastIndexOf('/') + 1)
            if (RETIRED_FACE_TF_MODELS.contains(fileName.toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("Retired FaceTF model $path in ${archive.name}")
            }
            if (path == FACE_TF_ASSETS + fileName && FACE_TF_HASHES.containsKey(fileName)) {
                if (entry.directory || entry.size <= 0 || assets.putIfAbsent(fileName, entry) != null) {
                    throw new IllegalStateException("Empty or duplicate $path in ${archive.name}")
                }
            }
        }
        def missing = FACE_TF_HASHES.keySet() - assets.keySet()
        if (!missing.empty) {
            throw new IllegalStateException("Missing FaceTF assets in ${archive.name}: $missing")
        }
        FACE_TF_HASHES.each { name, expected ->
            def entry = assets[name]
            if (archive.getInputStream(entry).withCloseable { sha256(it) } != expected) {
                throw new IllegalStateException("SHA-256 mismatch for ${entry.name} in ${archive.name}")
            }
            if (requireUncompressedModels && name.endsWith('.tflite') && entry.method != ZipEntry.STORED) {
                throw new IllegalStateException("FaceTF model ${entry.name} must be stored uncompressed in ${archive.name}")
            }
        }
    }

    static void verifyBiometricCore(ZipFile aar) {
        verifyArchiveHash(aar, 'libs/localauthentication-1.0.1.jar', HUAWEI_JAR_HASH, HUAWEI_REPACKED_JAR_HASH)
        if (aar.entries().count { it.name =~ /(?i)localauthentication[^\/]*\.jar$/ } != 1) {
            throw new IllegalStateException("Unexpected Huawei LocalAuthentication JAR in ${aar.name}")
        }
        verifyArchiveHash(aar, 'libs/soter-core2.2.3.jar', SOTER_JAR_HASH)
        if (aar.entries().count { it.name ==~ /libs\/soter-core[^\/]*\.jar/ } != 1) {
            throw new IllegalStateException("Unexpected Soter Core JAR in ${aar.name}")
        }
        def packagePath = 'aidl/com/tencent/soter/soterserver/'
        def parcelables = aar.entries().findAll { it.name.startsWith(packagePath) && it.name.endsWith('.aidl') }
                .collect { it.name.substring(packagePath.length()) }.sort()
        if (parcelables != ['SoterExportResult.aidl', 'SoterExtraParam.aidl', 'SoterSessionResult.aidl', 'SoterSignResult.aidl']) {
            throw new IllegalStateException("Unexpected Soter AIDL in ${aar.name}: $parcelables")
        }
        verifyArchiveHash(aar, 'META-INF/third-party-licenses/' + SOTER_LICENSE, SOTER_LICENSE_HASH)
        verifySoterLicense(aar)
    }

    static void verifySoterLicense(ZipFile archive) {
        verifyArchiveHash(archive, 'assets/' + SOTER_LICENSE, SOTER_LICENSE_HASH)
    }

    private static void verifyArchiveHash(ZipFile archive, String path, String... expected) {
        def entry = archive.getEntry(path)
        if (!(entry?.size > 0)) {
            throw new IllegalStateException("Missing or empty $path in ${archive.name}")
        }
        def actual = archive.getInputStream(entry).withCloseable { sha256(it) }
        if (!expected.contains(actual)) {
            throw new IllegalStateException("SHA-256 mismatch for $path in ${archive.name}")
        }
    }

    static Map<String, String> verifySdkInputs(Map<String, File> inputs, File model, File checksums,
                                              int pageSize = 16384) {
        def pins = new Properties()
        checksums.withInputStream { pins.load(it) }
        def hashes = inputs.collectEntries { name, file ->
            String expected = pins.getProperty(name)
            if (!(expected ==~ /[0-9a-f]{64}/)) {
                throw new IllegalStateException("Missing or invalid SDK SHA-256 pin for $name")
            }
            if (!file.isFile() || sha256(file) != expected) {
                throw new IllegalStateException("SDK SHA-256 mismatch or missing input: $file")
            }
            [(name): expected]
        }
        verifyZkAlignment(inputs.keySet(), pageSize) { path ->
            File library = inputs[path]
            library.withInputStream { arm64AlignmentIssue(it, library.length(), pageSize) }
        }
        if (model != null) {
            if (!model.isFile()) throw new IllegalStateException("Missing Sherpa model: $model")
            hashes["assets/$SHERPA_MODEL".toString()] = sha256(model)
        }
        return hashes
    }

    static Map<String, File> zkNativeInputs(File sdkDirectory) {
        def nativeDirectory = new File(sdkDirectory, 'jniLibs')
        Set<String> paths = ARM_ABIS.collectMany { abi -> ZK_LIBS.collect { "$abi/$it".toString() } }.toSet()
        requireFiles(nativeDirectory.toPath(), paths, 'ZK JNI')
        return paths.collectEntries { path -> [("jniLibs/$path".toString()): new File(nativeDirectory, path)] }
    }

    static String verifySdkPayload(File apk, boolean sherpa, boolean zk, String modelHash, Map sdkHashes = null,
                                   int pageSize = 16384) {
        Set<String> expected = [] as Set
        if (sherpa) {
            expected.add("assets/$SHERPA_MODEL".toString())
            SHERPA_ABIS.each { abi ->
                SHERPA_LIBS.each { expected.add("lib/$abi/$it".toString()) }
            }
        }
        if (zk) {
            ARM_ABIS.each { abi ->
                ZK_LIBS.each { expected.add("lib/$abi/$it".toString()) }
            }
        }
        new ZipFile(apk).withCloseable { zip ->
            Set<String> actual = [] as Set
            zip.entries().each { entry ->
                String name = entry.name
                String fileName = name.substring(name.lastIndexOf('/') + 1)
                if (name == "assets/$SHERPA_MODEL" || (name.startsWith('lib/') &&
                        (fileName in SHERPA_LIBS || fileName in ZK_LIBS))) {
                    if (entry.directory || entry.size <= 0 || !actual.add(name)) {
                        throw new IllegalStateException("Empty or duplicate $name in $apk")
                    }
                }
            }
            if (actual != expected) {
                throw new IllegalStateException("Vendor payload mismatch in $apk. Missing: ${expected - actual}; unexpected: ${actual - expected}")
            }
            if (zk && sdkHashes != null) {
                actual.findAll { it.tokenize('/').last() in ZK_LIBS }.each { path ->
                    def digest = zip.getInputStream(zip.getEntry(path)).withCloseable { sha256(it) }
                    if (digest != sdkHashes[path.replaceFirst('^lib/', 'jniLibs/')]) {
                        throw new IllegalStateException("ZKFinger payload SHA-256 mismatch: $path")
                    }
                }
            }
            verifyZkAlignment(actual, pageSize) { path ->
                def entry = zip.getEntry(path)
                zip.getInputStream(entry).withCloseable { arm64AlignmentIssue(it, entry.size, pageSize) }
            }
            if (sherpa) {
                def entry = zip.getEntry("assets/$SHERPA_MODEL")
                if (zip.getInputStream(entry).withCloseable { sha256(it) } != modelHash) {
                    throw new IllegalStateException("Packaged Sherpa model does not match the configured model in $apk")
                }
            }
        }
        return sha256(apk)
    }

    private static void verifyZkAlignment(Collection<String> paths, int pageSize, Closure<String> inspect) {
        if (!(pageSize in [4096, 16384])) throw new IllegalArgumentException("Unsupported page size: $pageSize")
        def failures = []
        paths.each { path ->
            if (path.contains('/arm64-v8a/') && path.substring(path.lastIndexOf('/') + 1) in ZK_LIBS) {
                try {
                    String issue = inspect(path)
                    if (issue) failures.add("$path: $issue")
                } catch (EOFException ignored) {
                    failures.add("$path: Truncated ELF data")
                } catch (IOException error) {
                    failures.add("$path: Cannot read ELF data ($error.message)")
                }
            }
        }
        if (failures) {
            throw new IllegalStateException("Selected ZKFinger libraries are incompatible with ${pageSize >> 10} KB pages.\n" +
                    failures.sort().join('\n'))
        }
    }

    // Read only the ELF64 header and program headers, including for compressed APK entries.
    private static String arm64AlignmentIssue(InputStream input, long size, int pageSize) {
        final int shift = Integer.numberOfTrailingZeros(pageSize)
        final int headerSize = 64
        final int entrySize = 56
        final int ptLoad = 1
        final int ptGnuRelro = 0x6474e552
        final int permissionsMask = 7 // PF_R | PF_W | PF_X
        def elf = ByteBuffer.wrap(input.readNBytes(headerSize)).order(ByteOrder.LITTLE_ENDIAN)
        if (elf.limit() != headerSize || elf.getInt(0) != 0x464c457f || elf.get(4) != 2 ||
                elf.get(5) != 1 || elf.get(6) != 1 || elf.getShort(16) != 3 || elf.getShort(18) != 183 ||
                elf.getInt(20) != 1 || elf.getShort(52) != headerSize) {
            return 'Invalid ARM64 ELF64 shared library'
        }
        long offset = elf.getLong(32)
        int tableSize = Short.toUnsignedInt(elf.getShort(56)) * entrySize
        if (elf.getShort(54) != entrySize || tableSize == 0 || tableSize > 65536 ||
                offset < headerSize || offset > size - tableSize) {
            return 'Invalid ELF program header table'
        }
        input.skipNBytes(offset - headerSize)
        def headers = ByteBuffer.wrap(input.readNBytes(tableSize)).order(ByteOrder.LITTLE_ENDIAN)
        if (headers.limit() != tableSize) return 'Truncated ELF program header table'

        def loads = []
        def relros = []
        for (int pos = 0; pos < tableSize; pos += entrySize) {
            int type = headers.getInt(pos)
            if (type != ptLoad && type != ptGnuRelro) continue
            long fileOffset = headers.getLong(pos + 8)
            long start = headers.getLong(pos + 16)
            long fileSize = headers.getLong(pos + 32)
            long memorySize = headers.getLong(pos + 40)
            if (start < 0 || memorySize < 0 || memorySize > Long.MAX_VALUE - start ||
                    fileOffset < 0 || fileSize < 0 || fileSize > memorySize || fileOffset > size - fileSize) {
                return 'Invalid ELF segment bounds'
            }
            long end = start + memorySize
            if (type == ptGnuRelro) {
                if (memorySize > 0) relros.add([start: start, end: end])
                continue
            }
            long alignment = headers.getLong(pos + 48)
            if (alignment < pageSize || Long.bitCount(alignment) != 1 || fileOffset % alignment != start % alignment) {
                return "Invalid PT_LOAD alignment for ${pageSize >> 10} KB pages"
            }
            if (memorySize == 0) continue
            def load = [start: start, end: end,
                        firstPage: start >>> shift, lastPage: (end - 1) >>> shift,
                        flags: headers.getInt(pos + 4) & permissionsMask,
                        fileBias: fileOffset - start, hasBss: fileSize < memorySize]
            // Bionic remaps the whole page, replacing both its permissions and any zero-filled tail.
            if (loads) {
                def previous = loads.last()
                if (start < previous.end) return 'Overlapping or unordered PT_LOAD segments'
                if (previous.lastPage == load.firstPage &&
                        (previous.hasBss || previous.flags != load.flags || previous.fileBias != load.fileBias)) {
                    return "Conflicting PT_LOAD mappings on a ${pageSize >> 10} KB page"
                }
            }
            loads.add(load)
        }
        if (!loads) return 'Missing PT_LOAD'
        if (pageSize == 4096 && !relros) return 'Official runtime requires GNU_RELRO'
        return relroAlignmentIssue(loads, relros, pageSize)
    }

    // Bionic protects whole pages. Check both edges, including pages shared with another LOAD.
    private static String relroAlignmentIssue(List<Map> loads, List<Map> relros, int pageSize) {
        final int shift = Integer.numberOfTrailingZeros(pageSize)
        final int pfWrite = 2
        for (def relro : relros) {
            long firstPage = relro.start >>> shift
            long lastPage = (relro.end - 1) >>> shift
            long nextPage = firstPage
            for (def load : loads) {
                if (load.lastPage < firstPage || load.firstPage > lastPage) continue
                if (load.firstPage <= nextPage) nextPage = load.lastPage + 1
                if ((load.flags & pfWrite) == 0) continue
                if (relro.start % pageSize != 0 && load.start < relro.start) {
                    return "GNU_RELRO starts at 0x${Long.toHexString(relro.start)} after writable data on the same page"
                }
                if (relro.end % pageSize != 0 && relro.end < load.end) {
                    return "GNU_RELRO ends at 0x${Long.toHexString(relro.end)} before writable data on the same page"
                }
            }
            if (nextPage <= lastPage) return "GNU_RELRO covers an unmapped ${pageSize >> 10} KB page"
        }
        return null
    }

    private static String sha256(File file) {
        return file.withInputStream { sha256(it) }
    }

    private static String sha256(InputStream input) {
        def digest = MessageDigest.getInstance('SHA-256')
        byte[] buffer = new byte[65536]
        int count
        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count)
        return HexFormat.of().formatHex(digest.digest())
    }
}
