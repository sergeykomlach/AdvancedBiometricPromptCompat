import java.nio.file.Files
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
    assert fixture.zkNativeInputs(zkDirectory).keySet() == zkNativeNames.toSet()
    new File(zkDirectory, 'jniLibs/arm64-v8a/libvendor-extra.so').text = 'unpinned native fixture'
    requireFailure('arm64-v8a/libvendor-extra.so') { fixture.zkNativeInputs(zkDirectory) }
    def archive = { List<String> entries, String modelContent = 'embedding model' ->
        File apk = File.createTempFile('fixture-', '.zip', root)
        new ZipOutputStream(apk.newOutputStream()).withCloseable { out ->
            entries.each { path ->
                out.putNextEntry(new ZipEntry(path))
                out.write((path == modelEntry ? modelContent : 'library fixture').getBytes('UTF-8'))
                out.closeEntry()
            }
        }
        apk
    }
    def sherpa = nativeEntries + modelEntry
    def both = sherpa + zkEntries
    fixture.verifySdkPayload(archive([]), false, false, null)
    fixture.verifySdkPayload(archive(sherpa), true, false, modelHash)
    fixture.verifySdkPayload(archive(both), true, true, modelHash)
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
    println 'Maven staging integrity and APK vendor payload regressions passed.'
} finally {
    assert temp.fileName.toString().startsWith('abpc-maven-fixture-')
    Files.walk(temp).withCloseable { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
}
