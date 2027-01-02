import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

def fixture = new GroovyClassLoader(getClass().classLoader).parseClass(
        new File('scripts/tests/MavenConsumerFixture.groovy'))
def temp = Files.createTempDirectory('abpc-maven-fixture-').toRealPath()
def root = temp.toFile()
def version = 'fixture-version'
def modules = ['common'] as Set

def requireFailure = { String message, Closure action ->
    try {
        action()
    } catch (IllegalStateException error) {
        assert error.message.contains(message) : error.message
        return
    }
    throw new AssertionError("Expected failure containing '$message'")
}

try {
    def stageBase = new File(root, 'stage')
    def checkout = new File(root, 'source')
    assert checkout.mkdirs()
    def sourceFile = new File(checkout, 'build.gradle')
    sourceFile.text = 'first source revision'
    def source = fixture.sourceFingerprint(checkout, modules)
    def artifact = { String content ->
        File file = File.createTempFile('artifact-', '.tmp', root)
        file.text = content
        file
    }
    def pom = artifact('pom')
    def inputs = [[classifier: null, extension: 'aar', file: artifact('binary')],
                  [classifier: 'sources', extension: 'jar', file: artifact('source')],
                  [classifier: 'javadoc', extension: 'jar', file: artifact('docs')]]
    def populate = { File candidate -> fixture.copyPublication(candidate, 'common', version, pom, inputs) }
    def first = fixture.stage(stageBase, version, modules, source, populate)
    def second = fixture.stage(stageBase, version, modules, source, populate)
    assert first != second
    assert fixture.verify(first, version, modules, source) == first
    assert fixture.verify(second, version, modules, source) == second
    fixture.verifyPublication(first, 'common', version, pom, inputs)
    def replacedInputs = inputs.collect { it.clone() }
    replacedInputs[0].file = artifact('different release binary')
    requireFailure('Publication input differs') { fixture.verifyPublication(first, 'common', version, pom, replacedInputs) }
    sourceFile.text = 'second source revision'
    requireFailure('source fingerprint') {
        fixture.verify(first, version, modules, fixture.sourceFingerprint(checkout, modules))
    }
    requireFailure('simulated validation failure') {
        fixture.stage(stageBase, version, modules, source) { candidate ->
            populate(candidate)
            throw new IllegalStateException('simulated validation failure')
        }
    }
    requireFailure('Incomplete or unexpected') {
        fixture.stage(stageBase, version, modules, source) { candidate -> new File(candidate, 'partial').text = 'partial' }
    }
    assert stageBase.listFiles().toList().toSet() == [first, second].toSet()
    requireFailure('does not match') { fixture.verify(first, 'wrong-version', modules, source) }
    requireFailure('does not match') { fixture.verify(first, version, fixture.ALL_MODULES, source) }
    new File(first, "dev/skomlach/common/$version/common-${version}.aar").text = 'altered binary'
    requireFailure('SHA-256 mismatch') { fixture.verify(first, version, modules, source) }
    assert fixture.verify(second, version, modules, source) == second
    new File(second, 'extra').text = 'unexpected'
    requireFailure('Incomplete or unexpected') { fixture.verify(second, version, modules, source) }

    def model = artifact('embedding model')
    def sdk = artifact('abc')
    def pins = artifact('runtime.aar=ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\n')
    def sdkHashes = fixture.verifySdkInputs(['runtime.aar': sdk], model, pins)
    assert sdkHashes['runtime.aar'] == 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'
    sdk.text = 'different SDK with matching name'
    requireFailure('SHA-256 mismatch') { fixture.verifySdkInputs(['runtime.aar': sdk], model, pins) }
    def modelEntry = 'assets/sherpa-onnx/speaker-embedding.onnx'
    def modelHash = sdkHashes[modelEntry]
    def nativeEntries = ['arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'].collectMany { abi ->
        ['libonnxruntime.so', 'libsherpa-onnx-c-api.so', 'libsherpa-onnx-cxx-api.so',
         'libsherpa-onnx-jni.so'].collect { "lib/$abi/$it".toString() }
    }
    def zkEntries = ['arm64-v8a', 'armeabi-v7a'].collectMany { abi ->
        ['libslkidcap.so', 'libzkalg12.so', 'libzkfinger10.so', 'libzksensorcore.so']
                .collect { "lib/$abi/$it".toString() }
    }
    def zkDirectory = new File(root, 'zk')
    def zkNativeNames = zkEntries.collect { it.replaceFirst('^lib/', 'jniLibs/') }
    def zkNativeFiles = zkNativeNames.collect { new File(zkDirectory, it) }
    zkNativeFiles.drop(1).each { file ->
        file.parentFile.mkdirs()
        file.text = 'ZK native fixture'
    }
    requireFailure(zkNativeNames[0].substring('jniLibs/'.length())) { fixture.zkNativeInputs(zkDirectory) }
    zkNativeFiles[0].text = 'missing native fixture restored'
    def zkInputs = fixture.zkNativeInputs(zkDirectory)
    assert zkInputs.keySet() == zkNativeNames.toSet()

    // ELF64 with PT_GNU_RELRO before PT_LOAD. Only p_memsz includes the writable BSS.
    def arm64 = { int relroSize, int loadSize, int alignment = 0x10000 ->
        def elf = ByteBuffer.allocate(176).order(ByteOrder.LITTLE_ENDIAN)
        elf.putInt(0, 0x464c457f).put(4, (byte) 2).put(5, (byte) 1).put(6, (byte) 1)
        elf.putShort(16, (short) 3).putShort(18, (short) 183).putInt(20, 1)
        elf.putLong(32, 64).putShort(52, (short) 64).putShort(54, (short) 56).putShort(56, (short) 2)
        elf.putInt(64, 0x6474e552).putLong(80, 0x20000).putLong(96, 176).putLong(104, relroSize)
        elf.putInt(120, 1).putInt(124, 6).putLong(136, 0x20000).putLong(152, 176)
        elf.putLong(160, loadSize).putLong(168, alignment)
        elf.array()
    }
    def aligned = arm64(0x4000, 0x4290)
    def sharedPage = arm64(0x3000, 0x3290)
    def verifyZk = { byte[] bytes, int pageSize = 16384 ->
        zkInputs.each { name, file -> if (name.contains('/arm64-v8a/')) file.bytes = bytes }
        def zkPins = artifact(zkInputs.collect { name, file ->
            "$name=" + MessageDigest.getInstance('SHA-256').digest(file.bytes).encodeHex()
        }.join('\n'))
        fixture.verifySdkInputs(zkInputs, null, zkPins, pageSize)
    }
    requireFailure('GNU_RELRO ends at 0x23000') { verifyZk(sharedPage) }
    verifyZk(sharedPage, 4096)
    requireFailure('GNU_RELRO ends') { verifyZk(arm64(0x2fff, 0x3290), 4096) }
    def spanning = arm64(0x4000, 0x3290)
    ByteBuffer.wrap(spanning).order(ByteOrder.LITTLE_ENDIAN).putLong(80, 0x1f000)
    requireFailure('GNU_RELRO ends at 0x23000') { verifyZk(spanning) }
    verifyZk(aligned)
    verifyZk(arm64(0x3000, 0x3000))
    def noRelro = arm64(0x3000, 0x3290)
    ByteBuffer.wrap(noRelro).order(ByteOrder.LITTLE_ENDIAN).putInt(64, 0)
    verifyZk(noRelro)
    requireFailure('Official runtime requires GNU_RELRO') { verifyZk(noRelro, 4096) }
    def readOnly = arm64(0x3000, 0x3290)
    ByteBuffer.wrap(readOnly).order(ByteOrder.LITTLE_ENDIAN).putInt(124, 4)
    verifyZk(readOnly)

    // Offsets and permissions must agree if two LOADs map the same virtual page.
    def sharedLoads = { int secondFlags, int secondOffset = 0x2000 ->
        def bytes = Arrays.copyOf(arm64(0x2000, 0x1000, 0x4000), 0x7000)
        def elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        elf.putInt(64, 1).putInt(68, 5).putLong(96, 0x2000).putLong(112, 0x4000)
        elf.putInt(124, secondFlags).putLong(128, secondOffset).putLong(136, 0x22000).putLong(152, 0x1000)
        bytes
    }
    verifyZk(sharedLoads(5))
    requireFailure('Conflicting PT_LOAD') { verifyZk(sharedLoads(6)) }
    requireFailure('Conflicting PT_LOAD') { verifyZk(sharedLoads(5, 0x6000)) }
    // Remapping the page from the same file can still overwrite the first LOAD's zero-filled tail.
    def bss = sharedLoads(6)
    def mapping = ByteBuffer.wrap(bss).order(ByteOrder.LITTLE_ENDIAN).putInt(68, 6)
    mapping.put(0x1000, (byte) 1)
    verifyZk(bss)
    mapping.putLong(96, 0x1000)
    requireFailure('Conflicting PT_LOAD') { verifyZk(bss) }
    mapping.putLong(128, 0x4000).putLong(136, 0x24000)
    verifyZk(bss)
    def adjacent = sharedLoads(6)
    // The first writable LOAD is completely RELRO. The next LOAD still needs its half of the page.
    ByteBuffer.wrap(adjacent).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(56, (short) 3).putInt(68, 6)
            .putInt(176, 0x6474e552).putLong(192, 0x20000).putLong(216, 0x2000)
    requireFailure('GNU_RELRO ends at 0x22000') { verifyZk(adjacent) }

    def leadingData = arm64(0x3000, 0x4290)
    ByteBuffer.wrap(leadingData).order(ByteOrder.LITTLE_ENDIAN).putLong(80, 0x21000)
    requireFailure('GNU_RELRO starts at 0x21000') { verifyZk(leadingData) }
    def unmapped = arm64(0x5000, 0x4290)
    ByteBuffer.wrap(unmapped).order(ByteOrder.LITTLE_ENDIAN).putLong(80, 0x1f000)
    requireFailure('unmapped') { verifyZk(unmapped) }
    // A non-aligned RELRO start at the start of its LOAD has no preceding writable bytes.
    def commonStart = Arrays.copyOf(arm64(0x3000, 0x3290, 0x4000), 0x1100)
    ByteBuffer.wrap(commonStart).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(72, 0x1000).putLong(80, 0x21000).putLong(128, 0x1000).putLong(136, 0x21000)
    verifyZk(commonStart)

    def wrongAbi = arm64(0x4000, 0x4290)
    ByteBuffer.wrap(wrongAbi).order(ByteOrder.LITTLE_ENDIAN).putShort(18, (short) 62)
    requireFailure('ARM64 ELF64') { verifyZk(wrongAbi) }
    requireFailure('PT_LOAD alignment') { verifyZk(arm64(0x4000, 0x4290, 4096)) }
    def badOffset = arm64(0x4000, 0x4290)
    ByteBuffer.wrap(badOffset).order(ByteOrder.LITTLE_ENDIAN).putLong(136, 0x21000)
    requireFailure('PT_LOAD alignment') { verifyZk(badOffset) }
    requireFailure('ELF64') { verifyZk(new byte[32]) }
    requireFailure('program header') { verifyZk(Arrays.copyOf(aligned, 175)) }
    def overflow = arm64(0x4000, 0x4290)
    ByteBuffer.wrap(overflow).order(ByteOrder.LITTLE_ENDIAN).putLong(160, Long.MAX_VALUE)
    requireFailure('segment bounds') { verifyZk(overflow) }
    new File(zkDirectory, 'jniLibs/arm64-v8a/libvendor-extra.so').text = 'unpinned native fixture'
    requireFailure('arm64-v8a/libvendor-extra.so') { fixture.zkNativeInputs(zkDirectory) }
    def archive = { List<String> entries, String modelContent = 'embedding model', byte[] zkLibrary = aligned ->
        File apk = File.createTempFile('fixture-', '.zip', root)
        new ZipOutputStream(apk.newOutputStream()).withCloseable { out ->
            entries.each { path ->
                out.putNextEntry(new ZipEntry(path))
                if (path in zkEntries && path.startsWith('lib/arm64-v8a/')) {
                    out.write(zkLibrary)
                } else {
                    out.write((path == modelEntry ? modelContent : 'library fixture').getBytes('UTF-8'))
                }
                out.closeEntry()
            }
        }
        apk
    }
    def sherpa = nativeEntries + modelEntry
    def both = sherpa + zkEntries
    fixture.verifySdkPayload(archive([]), false, false, null)
    fixture.verifySdkPayload(archive(sherpa), true, false, modelHash)
    def nativeHashes = zkNativeNames.collectEntries { path ->
        byte[] bytes = path.contains('/arm64-v8a/') ? aligned : 'library fixture'.getBytes('UTF-8')
        [(path): MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString()]
    }
    fixture.verifySdkPayload(archive(both), true, true, modelHash, nativeHashes)
    nativeHashes['jniLibs/arm64-v8a/libzkfinger10.so'] = '0' * 64
    requireFailure('lib/arm64-v8a/libzkfinger10.so') {
        fixture.verifySdkPayload(archive(both), true, true, modelHash, nativeHashes)
    }
    requireFailure('lib/arm64-v8a/libzksensorcore.so') {
        fixture.verifySdkPayload(archive(both, 'embedding model', sharedPage), true, true, modelHash)
    }
    fixture.verifySdkPayload(archive(both, 'embedding model', sharedPage), true, true, modelHash, null, 4096)
    requireFailure('Official runtime requires GNU_RELRO') {
        fixture.verifySdkPayload(archive(both, 'embedding model', noRelro), true, true, modelHash, null, 4096)
    }
    // A truncated compressed stream can end before e_phoff even when its ZIP size looks valid.
    def shortElf = Arrays.copyOf(aligned, 70)
    ByteBuffer.wrap(shortElf).order(ByteOrder.LITTLE_ENDIAN).putLong(32, 128)
    def truncatedApk = archive(zkEntries, '', shortElf)
    def zip = ByteBuffer.wrap(truncatedApk.bytes).order(ByteOrder.LITTLE_ENDIAN)
    int centralDirectory = zip.getInt(zip.limit() - 6)
    assert zip.getInt(centralDirectory) == 0x02014b50
    zip.putInt(centralDirectory + 24, 256)
    truncatedApk.bytes = zip.array()
    requireFailure('lib/arm64-v8a/libslkidcap.so: Truncated ELF') {
        fixture.verifySdkPayload(truncatedApk, false, true, null)
    }
    requireFailure(modelEntry) { fixture.verifySdkPayload(archive(nativeEntries), true, false, modelHash) }
    requireFailure('lib/x86/libsherpa-onnx-jni.so') {
        fixture.verifySdkPayload(archive(both - 'lib/x86/libsherpa-onnx-jni.so'), true, true, modelHash)
    }
    requireFailure('lib/arm64-v8a/libzksensorcore.so') {
        fixture.verifySdkPayload(archive(both - 'lib/arm64-v8a/libzksensorcore.so'), true, true, modelHash)
    }
    requireFailure('unexpected: [lib/arm64-v8a/libzksensorcore.so]') {
        fixture.verifySdkPayload(archive(sherpa + 'lib/arm64-v8a/libzksensorcore.so'), true, false, modelHash)
    }
    requireFailure('does not match the configured model') {
        fixture.verifySdkPayload(archive(sherpa, 'other model'), true, false, modelHash)
    }
    def hookProbePaths = ['arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64']
            .collect { "jni/$it/libabpc_hookprobe.so".toString() }
    new ZipFile(archive(hookProbePaths)).withCloseable { fixture.verifyHookProbe(it) }
    requireFailure('jni/x86_64/libabpc_hookprobe.so') {
        new ZipFile(archive(hookProbePaths.take(3))).withCloseable { fixture.verifyHookProbe(it) }
    }

    def faceAssetDir = 'assets/tf_bio/'
    def faceAssets = ['intel0095_float32.tflite', 'intel0095.LICENSE.txt', 'intel0095.NOTICE.txt', 'intel0095_gpu_prelu.patch',
                      'legacy_gpu_compatibility.bin', 'legacy_gpu_compatibility.LICENSE.txt',
                      'minifasnet_v2.tflite', 'minifasnet_v2.LICENSE.txt',
                      'FaceAntiSpoofing.tflite', 'FaceAntiSpoofing.LICENSE.txt'].collectEntries { name ->
        [("${faceAssetDir}$name".toString()): new File("biometric-custom-face-tf/src/main/$faceAssetDir$name").bytes]
    }
    def intelNotice = faceAssetDir + 'intel0095.NOTICE.txt'
    def binaryArchive = { Map<String, byte[]> entries, boolean stored ->
        File apk = File.createTempFile('binary-fixture-', '.zip', root)
        new ZipOutputStream(apk.newOutputStream()).withCloseable { out ->
            entries.each { path, bytes ->
                def entry = new ZipEntry(path)
                if (stored) {
                    def crc = new CRC32()
                    crc.update(bytes)
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.length
                    entry.crc = crc.value
                }
                out.putNextEntry(entry)
                out.write(bytes)
                out.closeEntry()
            }
        }
        apk
    }
    def verifyFaceArchive = { Map<String, byte[]> entries, boolean stored, boolean requireUncompressed ->
        new ZipFile(binaryArchive(entries, stored)).withCloseable { fixture.verifyFaceTfAssets(it, requireUncompressed) }
    }
    verifyFaceArchive(faceAssets, false, false)
    verifyFaceArchive(faceAssets, true, true)
    requireFailure('must be stored uncompressed') { verifyFaceArchive(faceAssets, false, true) }
    requireFailure('intel0095.NOTICE.txt') {
        verifyFaceArchive(faceAssets.findAll { path, bytes -> path != intelNotice }, false, false)
    }
    requireFailure('SHA-256 mismatch') {
        def tampered = new LinkedHashMap(faceAssets)
        tampered[faceAssetDir + 'minifasnet_v2.tflite'] = 'different model'.getBytes('UTF-8')
        verifyFaceArchive(tampered, false, false)
    }
    requireFailure('Retired FaceTF model') {
        def obsolete = new LinkedHashMap(faceAssets)
        obsolete[faceAssetDir + 'mobile_face_net.tflite'] = 'retired model'.getBytes('UTF-8')
        verifyFaceArchive(obsolete, false, false)
    }
    def soterLicense = 'TENCENT-SOTER-2.2.3-LICENSE.txt'
    def soterLicenseBytes = new File('biometric/third-party-licenses', soterLicense).bytes
    def soterJar = 'libs/soter-core2.2.3.jar'
    def soterCore = [(soterJar): new File('biometric', soterJar).bytes,
                     ("META-INF/third-party-licenses/$soterLicense".toString()): soterLicenseBytes,
                     ("assets/$soterLicense".toString()): soterLicenseBytes]
    def soterAidl = 'aidl/com/tencent/soter/soterserver/'
    new File('biometric/src/main', soterAidl).eachFileMatch(~/.*\.aidl/) { file ->
        soterCore[soterAidl + file.name] = file.bytes
    }
    def huaweiJar = 'libs/localauthentication-1.0.1.jar'
    def verifyCore = { entries ->
        new ZipFile(binaryArchive(entries, false)).withCloseable { fixture.verifyBiometricCore(it) }
    }
    requireFailure(huaweiJar) { verifyCore(soterCore) }
    def core = soterCore + [(huaweiJar): new File('biometric', huaweiJar).bytes]
    verifyCore(core)
    requireFailure('Unexpected Soter AIDL') {
        verifyCore(core + [(soterAidl + 'SoterDeviceResult.aidl'): new byte[0]])
    }
    requireFailure('Unexpected Soter AIDL') {
        verifyCore(core.findAll { path, bytes -> path != soterAidl + 'SoterSignResult.aidl' })
    }
    requireFailure('Unexpected Soter Core JAR') {
        verifyCore(core + ['libs/soter-core-old.jar': core[soterJar]])
    }
    [soterJar, huaweiJar].each { path ->
        requireFailure('SHA-256 mismatch') {
            verifyCore(core + [(path): 'different binary'.getBytes('UTF-8')])
        }
    }
    requireFailure('Unexpected Huawei') {
        verifyCore(core + ['libs/localauthentication-1.1.1.jar': core[huaweiJar]])
    }
    println 'Maven staging integrity, model and license assets, ZKFinger ELF alignment and APK vendor payload regressions passed.'
} finally {
    assert temp.fileName.toString().startsWith('abpc-maven-fixture-')
    Files.walk(temp).withCloseable { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
}
