import buildlogic.VerifyEngineIntegration
import buildlogic.VerifyEngineRuntimePack
import groovy.json.JsonOutput
import org.gradle.api.GradleException

import java.nio.file.Files
import java.security.MessageDigest

/** Runs the production verifier against temporary manifest, catalog, native source and Gradle fixtures. */
class VerifyEngineIntegrationRegression {
    static void main(String[] args) {
        Map<String, Closure> cases = [
            'complete debug catalog, manifest, Gradle map and native source pass': { Fixture fixture ->
                assert fixture.catalog.routes.size() == 30
                assert fixture.catalog.auxiliary.size() == 3
                assert fixture.catalog.packs.size() == 11
                fixture.verify()
            },
            'release variant uses the same catalog and reports its own variant name': { Fixture fixture ->
                fixture.variantName = 'release'
                fixture.verify()
            },
            'KIRIKIRI conditional kernel routes accept empty packs and krkrwgpu3 dependency': { Fixture fixture ->
                assert fixture.route('KIRIKIRI', '1.3.4').packs == []
                assert fixture.route('KIRIKIRI', '1.3.9').packs == []
                assert fixture.route('KIRIKIRI', 'krkrwgpu3').packs == ['krkrwgpu3']
                fixture.verify()
            },
            'shared runtime packs are accepted across multiple routes': { Fixture fixture ->
                assert fixture.catalog.routes.findAll { 'siglus' in it.packs }.collect { it.engine } ==
                    ['SIGLUS', 'REALLIVE', 'AVG32', 'UK2']
                assert fixture.catalog.routes.findAll { 'ijk' in it.packs }.collect { it.engine } ==
                    ['ONS', 'ARTEMIS', 'ARTEMIS', 'ARTEMIS', 'ARTEMIS']
                assert fixture.catalog.routes.findAll { 'xsystem' in it.packs }.collect { it.engine } ==
                    ['XSYS35', 'XSYS4']
                assert fixture.catalog.routes.findAll { 'ocs2' in it.packs }.collect { it.engine } ==
                    ['CATSYSTEM2']
                fixture.verify()
            },
            'MKXP_Z route binds the built-in mkxp-z host and mkxp pack': { Fixture fixture ->
                def route = fixture.route('MKXP_Z')
                assert route.activity == 'com.core.mkxp.MkxpActivity'
                assert route.process == ':mkxp'
                assert route.packs == ['mkxp']
                fixture.verify()
            },
            'CATSYSTEM2 route binds the built-in OCS2 host and ocs2 pack': { Fixture fixture ->
                def route = fixture.route('CATSYSTEM2')
                assert route.activity == 'com.core.ocs2.Ocs2Activity'
                assert route.process == ':ocs2'
                assert route.packs == ['ocs2']
                fixture.verify()
            },
            'catalog missing CATSYSTEM2 route is rejected': { Fixture fixture ->
                fixture.catalog.routes.removeAll { it.engine == 'CATSYSTEM2' }
                expectFailure(
                    ['variant=debug', 'engine=CATSYSTEM2', 'do not cover', 'gradle/engine-integration.json'],
                    ['engine=FVP', 'merged manifest']) { fixture.verify() }
            },
            'explicit empty packs array declares no runtime dependency': { Fixture fixture ->
                fixture.route('FVP').packs = []
                fixture.verify()
            },
            'VIDEO auxiliary may declare ARTEMIS as playtime engine': { Fixture fixture ->
                assert fixture.auxiliary('com.ies_net.artemis.VideoViewActivity').playtimeEngine == 'ARTEMIS'
                fixture.verify()
            },
            'duplicate JSON keys in catalog are rejected': { Fixture fixture ->
                fixture.rawCatalogText = '{"routes":[],"routes":[],"auxiliary":[],"packs":{}}'
                expectFailure(
                    ['variant=debug', 'duplicate JSON key', 'routes', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'catalog missing a required auxiliary role is rejected': { Fixture fixture ->
                fixture.catalog.auxiliary.removeAll { it.role == 'MANUAL' }
                expectFailure(
                    ['variant=debug', 'auxiliary is missing required role', 'MANUAL',
                     'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'AUDIT and MANUAL auxiliary with null playtime engine pass': { Fixture fixture ->
                assert fixture.auxiliary('com.core.xsys4.Xs4AuditActivity').playtimeEngine == null
                assert fixture.auxiliary('com.core.xsys4.Xs4ManualActivity').playtimeEngine == null
                fixture.verify()
            },
            'missing manifest component is rejected with engine and sources': { Fixture fixture ->
                fixture.manifestActivities.removeAll { it.name == 'com.akira.tyranoemu.remote.Kirikiroid134' }
                expectFailure(
                    ['variant=debug', 'engine=KIRIKIRI', 'activity=com.akira.tyranoemu.remote.Kirikiroid134',
                     'missing from merged manifest', 'gradle/engine-integration.json route', 'merged manifest'],
                    ['engine=FVP', 'processDebugManifest']) { fixture.verify() }
            },
            'missing auxiliary manifest component is rejected with role and sources': { Fixture fixture ->
                fixture.manifestActivities.removeAll { it.name == 'com.core.xsys4.Xs4ManualActivity' }
                expectFailure(
                    ['variant=debug', 'engine=auxiliary', 'role=MANUAL', 'activity=com.core.xsys4.Xs4ManualActivity',
                     'missing from merged manifest', 'gradle/engine-integration.json auxiliary', 'merged manifest'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'missing VIDEO auxiliary manifest component reports ARTEMIS engine': { Fixture fixture ->
                fixture.manifestActivities.removeAll { it.name == 'com.ies_net.artemis.VideoViewActivity' }
                expectFailure(
                    ['variant=debug', 'engine=ARTEMIS', 'role=VIDEO',
                     'activity=com.ies_net.artemis.VideoViewActivity', 'missing from merged manifest',
                     'gradle/engine-integration.json auxiliary', 'merged manifest'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'duplicate manifest component declaration is rejected': { Fixture fixture ->
                def entry = fixture.manifestActivities.find { it.name == 'com.core.sena.SenaActivity' }
                fixture.manifestActivities << new LinkedHashMap(entry)
                expectFailure(
                    ['variant=debug', 'engine=SOFTPAL', 'activity=com.core.sena.SenaActivity',
                     'declared 2 times in merged manifest', 'gradle/engine-integration.json route', 'merged manifest'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'manifest component in the wrong process is rejected': { Fixture fixture ->
                fixture.manifestActivities.find { it.name == 'com.core.fvp.FvpActivity' }.process = ':wrong'
                expectFailure(
                    ['variant=debug', 'engine=FVP', 'activity=com.core.fvp.FvpActivity',
                     'process mismatch in merged manifest', 'expected ":fvp"', 'found ":wrong"',
                     'gradle/engine-integration.json route', 'merged manifest'],
                    ['engine=SOFTPAL']) { fixture.verify() }
            },
            'manifest component exported as true is rejected': { Fixture fixture ->
                fixture.manifestActivities.find { it.name == 'com.core.ethornell.EthornellActivity' }.exported = 'true'
                expectFailure(
                    ['variant=debug', 'engine=ETHORNELL', 'activity=com.core.ethornell.EthornellActivity',
                     'exported mismatch in merged manifest', 'expected "false"', 'found "true"',
                     'gradle/engine-integration.json route', 'merged manifest'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'release manifest failure reports the release variant': { Fixture fixture ->
                fixture.variantName = 'release'
                fixture.manifestActivities.removeAll { it.name == 'com.core.fvp.FvpActivity' }
                expectFailure(
                    ['variant=release', 'engine=FVP', 'missing from merged manifest',
                     'gradle/engine-integration.json route', 'merged manifest'],
                    ['variant=debug']) { fixture.verify() }
            },
            'route missing packs field is rejected as undeclared': { Fixture fixture ->
                fixture.route('FVP').remove('packs')
                expectFailure(
                    ['variant=debug', 'engine=FVP', "missing required field 'packs'", 'undeclared', 'use []',
                     'gradle/engine-integration.json'],
                    ['engine=ONS', 'merged manifest']) { fixture.verify() }
            },
            'route packs field with a wrong type is rejected': { Fixture fixture ->
                fixture.route('ONS').packs = null
                expectFailure(
                    ['variant=debug', 'engine=ONS', "field 'packs' must be an array of runtime pack ids",
                     'gradle/engine-integration.json'],
                    ['engine=FVP', 'merged manifest']) { fixture.verify() }
            },
            'route referencing an undeclared pack is rejected with all three sources': { Fixture fixture ->
                fixture.route('FVP').packs = ['bogus']
                expectFailure(
                    ['variant=debug', 'engine=FVP', "undeclared runtime pack 'bogus'",
                     'gradle/engine-integration.json packs', 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'NativeRuntimePack.kt'],
                    ['engine=ONS', 'merged manifest']) { fixture.verify() }
            },
            'route listing the same pack twice is rejected': { Fixture fixture ->
                fixture.route('ONS').packs = ['ijk', 'ijk']
                expectFailure(
                    ['variant=debug', 'engine=ONS', "duplicate runtime pack 'ijk'", 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'duplicate route identity is rejected': { Fixture fixture ->
                fixture.catalog.routes << new LinkedHashMap(fixture.route('TYRANO'))
                expectFailure(
                    ['variant=debug', 'engine=TYRANO', 'duplicate route', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'one Web engine can reuse a discriminator across versions': { Fixture fixture ->
                assert fixture.route('RPG_MV', 'v1').discriminator == fixture.route('RPG_MV', 'v2').discriminator
                fixture.verify()
            },
            'first shared framebuffer route missing its discriminator is rejected': { Fixture fixture ->
                fixture.route('REALLIVE').remove('discriminator')
                expectFailure(['engine=REALLIVE', 'shared host requires a discriminator',
                               'gradle/engine-integration.json']) { fixture.verify() }
            },
            'null discriminator on one shared Web version is rejected': { Fixture fixture ->
                fixture.route('RPG_MV', 'v2').discriminator = null
                expectFailure(['engine=RPG_MV', 'version=v2', 'shared host requires a discriminator']) {
                    fixture.verify()
                }
            },
            'blank discriminator on shared Web host is rejected': { Fixture fixture ->
                fixture.route('WEB_OTHER').discriminator = '   '
                expectFailure(['engine=WEB_OTHER', "field 'discriminator'", 'non-empty string']) { fixture.verify() }
            },
            'distinct but incorrect framebuffer discriminator is rejected': { Fixture fixture ->
                fixture.route('AVG32').discriminator = 'AVG32'
                expectFailure(['engine=AVG32', "expected discriminator 'avg32'"]) { fixture.verify() }
            },
            'discriminator collision across framebuffer engines is rejected': { Fixture fixture ->
                fixture.route('UK2').discriminator = 'reallive'
                expectFailure(['engine=REALLIVE', 'engine=UK2', 'conflicting host ownership']) { fixture.verify() }
            },
            'conflicting host ownership is rejected': { Fixture fixture ->
                fixture.route('VN').discriminator = 'Tyrano'
                expectFailure(
                    ['variant=debug', 'engine=TYRANO', 'engine=VN', 'conflicting host ownership',
                     'activity=com.core.tyrano.TyranoActivity', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'conflicting processes for one activity are rejected': { Fixture fixture ->
                fixture.route('VN').process = ':vn'
                expectFailure(
                    ['variant=debug', 'engine=TYRANO', 'engine=VN', 'conflicting processes',
                     'activity=com.core.tyrano.TyranoActivity', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'missing built-in engine coverage is rejected': { Fixture fixture ->
                fixture.catalog.routes.removeAll { it.engine == 'FVP' }
                expectFailure(
                    ['variant=debug', 'engine=FVP', 'do not cover', 'gradle/engine-integration.json'],
                    ['engine=ONS', 'merged manifest']) { fixture.verify() }
            },
            'route with a non-GAME role is rejected': { Fixture fixture ->
                fixture.route('ONS').role = 'AUDIT'
                expectFailure(
                    ['variant=debug', 'engine=ONS', 'role must be "GAME"', 'found "AUDIT"',
                     'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'route missing version field is rejected': { Fixture fixture ->
                fixture.route('CMVS').remove('version')
                expectFailure(
                    ['variant=debug', 'engine=CMVS', "missing required field 'version'",
                     'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'duplicate auxiliary component is rejected': { Fixture fixture ->
                fixture.catalog.auxiliary << new LinkedHashMap(fixture.auxiliary('com.core.xsys4.Xs4AuditActivity'))
                expectFailure(
                    ['variant=debug', 'engine=auxiliary', 'role=AUDIT', 'activity=com.core.xsys4.Xs4AuditActivity',
                     'duplicate auxiliary component', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'auxiliary activity colliding with a route host is rejected': { Fixture fixture ->
                fixture.auxiliary('com.core.xsys4.Xs4AuditActivity').activity = 'com.core.fvp.FvpActivity'
                expectFailure(
                    ['variant=debug', 'activity=com.core.fvp.FvpActivity', 'as both route engine=FVP',
                     'engine=auxiliary role=AUDIT', 'gradle/engine-integration.json'],
                    ['merged manifest']) { fixture.verify() }
            },
            'auxiliary with an unknown role is rejected': { Fixture fixture ->
                fixture.auxiliary('com.core.xsys4.Xs4AuditActivity').role = 'GAME'
                expectFailure(
                    ['variant=debug', 'engine=auxiliary', 'role must be one of', 'activity=com.core.xsys4.Xs4AuditActivity',
                     'found "GAME"', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'AUDIT auxiliary with playtimeEngine is rejected': { Fixture fixture ->
                fixture.auxiliary('com.core.xsys4.Xs4AuditActivity').playtimeEngine = 'ARTEMIS'
                expectFailure(
                    ['variant=debug', 'role=AUDIT', 'activity=com.core.xsys4.Xs4AuditActivity',
                     'playtimeEngine=null', 'playtimeEngine "ARTEMIS"', 'engine=ARTEMIS', 'AUDIT/MANUAL',
                     'gradle/engine-integration.json'],
                    ['engine=FVP', 'merged manifest']) { fixture.verify() }
            },
            'MANUAL auxiliary with playtimeEngine is rejected': { Fixture fixture ->
                fixture.auxiliary('com.core.xsys4.Xs4ManualActivity').playtimeEngine = 'KIRIKIRI'
                expectFailure(
                    ['variant=debug', 'role=MANUAL', 'activity=com.core.xsys4.Xs4ManualActivity',
                     'playtimeEngine=null', 'playtimeEngine "KIRIKIRI"', 'engine=KIRIKIRI', 'AUDIT/MANUAL',
                     'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'VIDEO auxiliary without ARTEMIS playtimeEngine is rejected': { Fixture fixture ->
                fixture.auxiliary('com.ies_net.artemis.VideoViewActivity').playtimeEngine = null
                expectFailure(
                    ['variant=debug', 'role=VIDEO', 'activity=com.ies_net.artemis.VideoViewActivity',
                     'playtimeEngine="ARTEMIS"', 'engine=ARTEMIS', 'found null', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'VIDEO auxiliary with another playtimeEngine is rejected': { Fixture fixture ->
                fixture.auxiliary('com.ies_net.artemis.VideoViewActivity').playtimeEngine = 'ONS'
                expectFailure(
                    ['variant=debug', 'role=VIDEO', 'activity=com.ies_net.artemis.VideoViewActivity',
                     'playtimeEngine="ARTEMIS"', 'engine=ARTEMIS', 'found "ONS"', 'engine=ONS',
                     'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'auxiliary missing playtimeEngine field is rejected': { Fixture fixture ->
                fixture.auxiliary('com.core.xsys4.Xs4AuditActivity').remove('playtimeEngine')
                expectFailure(
                    ['variant=debug', 'engine=auxiliary', 'role=AUDIT', "missing required field 'playtimeEngine'",
                     'use null', 'gradle/engine-integration.json'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'Gradle map missing a declared pack is rejected': { Fixture fixture ->
                fixture.bundledPacks.remove('sena')
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'gradle/engine-integration.json packs', 'engine=SOFTPAL'],
                    ['engine=FVP', 'merged manifest']) { fixture.verify() }
            },
            'Gradle map with an extra pack is rejected': { Fixture fixture ->
                fixture.bundledPacks['extra'] = ['libextra.so']
                expectFailure(
                    ['variant=debug', "runtime pack 'extra'", 'not present',
                     'app/build.gradle.kts bundledEngineRuntimePacks', 'gradle/engine-integration.json packs',
                     "engine=(none reference pack 'extra')"],
                    ['engine=FVP']) { fixture.verify() }
            },
            'Gradle map with a wrong library name is rejected': { Fixture fixture ->
                fixture.bundledPacks['sena'] = ['libwrong.so']
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'library mismatch', 'libwrong.so',
                     'gradle/engine-integration.json packs', 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'Gradle map with a duplicate library name is rejected': { Fixture fixture ->
                fixture.bundledPacks['ijk'] = ['libijkffmpeg.so', 'libijksdl.so', 'libijksdl.so', 'libijkplayer.so']
                expectFailure(
                    ['variant=debug', "pack 'ijk'", 'duplicate library', 'libijksdl.so',
                     'app/build.gradle.kts bundledEngineRuntimePacks', 'engine=ONS', 'engine=ARTEMIS'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'catalog pack with a duplicate library name is rejected': { Fixture fixture ->
                fixture.catalog.packs['siglus'] = ['libsiglus.so', 'libsiglus.so']
                expectFailure(
                    ['variant=debug', "pack 'siglus'", 'duplicate library', 'libsiglus.so',
                     'gradle/engine-integration.json packs', 'engine=SIGLUS', 'engine=REALLIVE'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack library list mismatch is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText.replace(
                    'PACK_SENA to listOf("libsena.so")', 'PACK_SENA to listOf("libwrong.so")')
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'library mismatch', 'libwrong.so',
                     'NativeRuntimePack.kt PACK_LIBRARIES', 'gradle/engine-integration.json packs', 'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack missing PACK constant is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText.replace(
                    '    const val PACK_SENA = "sena"\n', '')
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'NativeRuntimePack.kt', 'missing pack constant PACK_SENA',
                     'gradle/engine-integration.json packs', 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack constant with a wrong pack id is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText.replace(
                    'const val PACK_SENA = "sena"', 'const val PACK_SENA = "softpal"')
                expectFailure(
                    ['variant=debug', "pack 'softpal'", "expected pack 'sena'", 'PACK_SENA', 'NativeRuntimePack.kt',
                     'gradle/engine-integration.json packs', 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack constant with a mismatched name is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText
                    .replace('const val PACK_SENA = "sena"', 'const val PACK_OTHER = "sena"')
                    .replace('PACK_SENA to listOf', 'PACK_OTHER to listOf')
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'PACK_OTHER', 'must be named PACK_SENA', 'NativeRuntimePack.kt',
                     'gradle/engine-integration.json packs', 'app/build.gradle.kts bundledEngineRuntimePacks',
                     'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack PACK_LIBRARIES missing a pack is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText.replace(
                    '        PACK_SENA to listOf("libsena.so"),\n', '')
                expectFailure(
                    ['variant=debug', "runtime pack 'sena'", 'PACK_LIBRARIES is missing',
                     'NativeRuntimePack.kt PACK_LIBRARIES', 'gradle/engine-integration.json packs',
                     'app/build.gradle.kts bundledEngineRuntimePacks', 'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'NativeRuntimePack duplicate library name is rejected': { Fixture fixture ->
                fixture.nativeSourceText = fixture.nativeSourceText.replace(
                    'PACK_SENA to listOf("libsena.so")', 'PACK_SENA to listOf("libsena.so", "libsena.so")')
                expectFailure(
                    ['variant=debug', "pack 'sena'", 'duplicate library', 'libsena.so',
                     'NativeRuntimePack.kt PACK_LIBRARIES', 'engine=SOFTPAL'],
                    ['engine=FVP']) { fixture.verify() }
            },
            'Siglus runtime patch provenance matches filename order regardless of input order': { Fixture fixture ->
                File first = fixture.runtimePatch('0001-first.patch', 'first patch')
                File second = fixture.runtimePatch('0002-second.patch', 'second patch')
                fixture.verifyRuntimeProvenance([second, first],
                    [patches: [Fixture.patchRecord(first), Fixture.patchRecord(second)]])
            },
            'Siglus legacy provenance is rejected when repository patches exist': { Fixture fixture ->
                File patch = fixture.runtimePatch('0001-local.patch')
                expectFailure(["Runtime patches for engine runtime pack 'siglus'", 'do not match']) {
                    fixture.verifyRuntimeProvenance([patch])
                }
            },
            'Siglus runtime provenance rejects modified patch bytes': { Fixture fixture ->
                File patch = fixture.runtimePatch('0001-local.patch')
                Map record = Fixture.patchRecord(patch)
                patch.setText('changed after runtime build', 'UTF-8')
                expectFailure(["Runtime patches for engine runtime pack 'siglus'", 'do not match']) {
                    fixture.verifyRuntimeProvenance([patch], [patches: [record]])
                }
            },
            'Siglus runtime provenance rejects an unrecorded repository patch': { Fixture fixture ->
                File patch = fixture.runtimePatch('0001-local.patch')
                expectFailure(["Runtime patches for engine runtime pack 'siglus'", 'do not match']) {
                    fixture.verifyRuntimeProvenance([patch], [patches: []])
                }
            },
            'Siglus runtime provenance rejects a renamed patch with identical bytes': { Fixture fixture ->
                File patch = fixture.runtimePatch('0001-local.patch')
                Map record = Fixture.patchRecord(patch)
                File renamed = new File(patch.parentFile, '0002-renamed.patch')
                assert patch.renameTo(renamed)
                expectFailure(["Runtime patches for engine runtime pack 'siglus'", 'do not match']) {
                    fixture.verifyRuntimeProvenance([renamed], [patches: [record]])
                }
            },
            'Siglus runtime provenance rejects removal of the last repository patch': { Fixture fixture ->
                File patch = fixture.runtimePatch('0001-local.patch')
                Map record = Fixture.patchRecord(patch)
                assert patch.delete()
                expectFailure(["Runtime patches for engine runtime pack 'siglus'", 'do not match']) {
                    fixture.verifyRuntimeProvenance([], [patches: [record]])
                }
            },
            'Siglus legacy provenance is accepted without repository patches': { Fixture fixture ->
                fixture.verifyRuntimeProvenance([])
                fixture.verifyRuntimeProvenance([], [patches: []])
            },
            'other runtime packs accept provenance without patch records': { Fixture fixture ->
                ['cmvs', 'sena'].each { packId ->
                    fixture.verifyRuntimeProvenance([], [:], packId)
                    fixture.verifyRuntimeProvenance([], [patches: [[path: 'legacy.patch']]], packId)
                }
            },
            'runtime library SHA-256 remains mandatory for every provenance pack': { Fixture fixture ->
                ['siglus', 'cmvs', 'sena'].each { packId ->
                    expectFailure(["in runtime pack '${packId}'", 'does not match']) {
                        fixture.verifyRuntimeProvenance([], [sha256: '0' * 64], packId)
                    }
                }
            },
        ]
        cases.each { name, check ->
            File root = Files.createTempDirectory('engine-integration-regression-').toFile()
            try {
                check.call(new Fixture(root))
                println('PASS: ' + name)
            } finally {
                root.deleteDir()
            }
        }
        println('Engine integration regressions passed: ' + cases.size())
    }

    private static void expectFailure(
            List<String> expected, List<String> forbidden = [], Closure action) {
        try {
            action.call()
        } catch (GradleException failure) {
            String message = failure.message
            expected.each { token ->
                assert message.contains(token): "Expected message to contain '${token}', got: ${message}"
            }
            forbidden.each { token ->
                assert !message.contains(token): "Expected message not to contain '${token}', got: ${message}"
            }
            return
        }
        throw new AssertionError((Object) ('Expected verifier failure containing: ' + expected.join(', ')))
    }

    private static final class Fixture {
        final File root
        final File manifestFile
        final File catalogFile
        final File nativeSourceFile
        Map<String, List<String>> bundledPacks
        Map catalog
        List<Map<String, Object>> manifestActivities
        String nativeSourceText
        String variantName
        String rawCatalogText

        Fixture(File root) {
            this.root = root
            manifestFile = new File(root, 'AndroidManifest.xml')
            catalogFile = new File(root, 'engine-integration.json')
            nativeSourceFile = new File(root, 'NativeRuntimePack.kt')
            reset()
        }

        void reset() {
            catalog = defaultCatalog()
            bundledPacks = defaultPacks()
            manifestActivities = defaultManifestActivities()
            nativeSourceText = buildNativeSource(defaultPacks())
            variantName = 'debug'
        }

        Map route(String engine, String version = null) {
            catalog.routes.find { it.engine == engine && it.version == version }
        }

        Map auxiliary(String activity) {
            catalog.auxiliary.find { it.activity == activity }
        }

        void verify() {
            writeCatalog()
            writeNativeSource()
            writeManifest()
            try {
                VerifyEngineIntegration.EngineIntegrationVerifier.verify(
                    manifestFile, variantName, bundledPacks, nativeSourceFile, catalogFile)
            } catch (GradleException failure) {
                assert !failure.message.contains(root.canonicalPath): failure.message
                assert !failure.message.contains(root.absolutePath): failure.message
                throw failure
            }
        }

        File runtimePatch(String name, String content = 'local patch') {
            File patch = new File(root, 'patches/' + name)
            patch.parentFile.mkdirs()
            patch.setText(content, 'UTF-8')
            return patch
        }

        static Map patchRecord(File patch) {
            [file: patch.name, sha256: digest(patch)]
        }

        void verifyRuntimeProvenance(Collection<File> patchFiles, Map fields = [:], String packId = 'siglus') {
            File library = new File(root, 'libruntime.so')
            library.setText('runtime bytes', 'UTF-8')
            File provenance = new File(root, 'runtime-provenance.json')
            provenance.setText(JsonOutput.toJson([sha256: digest(library)] + fields), 'UTF-8')
            VerifyEngineRuntimePack.verifyProvenance(
                library.toPath(), library.name, packId, provenance, patchFiles)
        }

        private static String digest(File file) {
            MessageDigest.getInstance('SHA-256').digest(file.bytes).encodeHex().toString()
        }

        private void writeCatalog() {
            catalogFile.setText(rawCatalogText ?: JsonOutput.toJson(catalog), 'UTF-8')
        }

        private void writeNativeSource() {
            nativeSourceFile.setText(nativeSourceText, 'UTF-8')
        }

        private void writeManifest() {
            StringBuilder xml = new StringBuilder()
            xml << '<?xml version="1.0" encoding="utf-8"?>\n'
            xml << '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.tyranor.next">\n'
            xml << '    <application>\n'
            manifestActivities.each { entry ->
                xml << '        <activity android:name="' + entry.name + '" android:process="' + entry.process + '" android:exported="' + entry.exported + '" />\n'
            }
            xml << '    </application>\n'
            xml << '</manifest>\n'
            manifestFile.setText(xml.toString(), 'UTF-8')
        }

        static Map defaultCatalog() {
            [
                routes: defaultRoutes(),
                auxiliary: [
                    [activity: 'com.core.xsys4.Xs4AuditActivity', process: ':xsys4audit',
                     role: 'AUDIT', playtimeEngine: null],
                    [activity: 'com.core.xsys4.Xs4ManualActivity', process: ':xsys4',
                     role: 'MANUAL', playtimeEngine: null],
                    [activity: 'com.ies_net.artemis.VideoViewActivity', process: ':artemis',
                     role: 'VIDEO', playtimeEngine: 'ARTEMIS'],
                ],
                packs: defaultPacks(),
            ]
        }

        static List<Map<String, Object>> defaultRoutes() {
            [
                [engine: 'KIRIKIRI', version: '1.3.4', activity: 'com.akira.tyranoemu.remote.Kirikiroid134',
                 process: ':kirikiri2', role: 'GAME', packs: []],
                [engine: 'KIRIKIRI', version: '1.3.9', activity: 'com.akira.tyranoemu.remote.Kirikiroid139',
                 process: ':kirikiri2', role: 'GAME', packs: []],
                [engine: 'KIRIKIRI', version: 'krkrwgpu3', activity: 'com.core.krkrwgpu3.KrkrWgpu3Activity',
                 process: ':krkrwgpu3', role: 'GAME', packs: ['krkrwgpu3']],
                [engine: 'ONS', version: null, activity: 'com.yuri.onscripter.ONScripter',
                 process: ':ons', role: 'GAME', packs: ['ijk']],
                [engine: 'ARTEMIS', version: '1', activity: 'com.akira.tyranoemu.remote.ArtemisActivityV1',
                 process: ':artemis', role: 'GAME', packs: ['ijk']],
                [engine: 'ARTEMIS', version: '2', activity: 'com.akira.tyranoemu.remote.ArtemisActivityV2',
                 process: ':artemis.compat', role: 'GAME', packs: ['ijk']],
                [engine: 'ARTEMIS', version: '6', activity: 'com.akira.tyranoemu.remote.ArtemisActivityV6',
                 process: ':artemis.v6', role: 'GAME', packs: ['ijk']],
                [engine: 'ARTEMIS', version: 'clean', activity: 'com.akira.tyranoemu.remote.ArtemisActivityClean',
                 process: ':artemis.clean', role: 'GAME', packs: ['ijk']],
                [engine: 'TYRANO', version: null, activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'Tyrano'],
                [engine: 'VN', version: null, activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'VN'],
                [engine: 'WEB_OTHER', version: null, activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'WebOther'],
                [engine: 'RPG_MV', version: 'v0', activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'RPG'],
                [engine: 'RPG_MV', version: 'v1', activity: 'com.core.rpgmaker.RpgMakerActivity',
                 process: ':rpgmaker', role: 'GAME', packs: [], discriminator: 'RPG'],
                [engine: 'RPG_MV', version: 'v2', activity: 'com.core.rpgmaker.RpgMakerActivity',
                 process: ':rpgmaker', role: 'GAME', packs: [], discriminator: 'RPG'],
                [engine: 'RPG_MZ', version: 'v0', activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'RMMZ'],
                [engine: 'RPG_MZ', version: 'v1', activity: 'com.core.tyrano.TyranoActivity',
                 process: ':tyrano', role: 'GAME', packs: [], discriminator: 'RMMZ'],
                [engine: 'RPG_MZ', version: 'v2', activity: 'com.core.rpgmaker.RpgMakerActivity',
                 process: ':rpgmaker', role: 'GAME', packs: [], discriminator: 'RMMZ'],
                [engine: 'SIGLUS', version: null, activity: 'com.core.siglus.SiglusActivity',
                 process: ':siglus', role: 'GAME', packs: ['siglus']],
                [engine: 'REALLIVE', version: null, activity: 'com.core.games.FramebufferGameActivity',
                 process: ':fbgames', role: 'GAME', packs: ['siglus'], discriminator: 'reallive'],
                [engine: 'AVG32', version: null, activity: 'com.core.games.FramebufferGameActivity',
                 process: ':fbgames', role: 'GAME', packs: ['siglus'], discriminator: 'avg32'],
                [engine: 'UK2', version: null, activity: 'com.core.games.FramebufferGameActivity',
                 process: ':fbgames', role: 'GAME', packs: ['siglus'], discriminator: 'uk2'],
                [engine: 'FVP', version: null, activity: 'com.core.fvp.FvpActivity',
                 process: ':fvp', role: 'GAME', packs: ['fvp']],
                [engine: 'SOFTPAL', version: null, activity: 'com.core.sena.SenaActivity',
                 process: ':sena', role: 'GAME', packs: ['sena']],
                [engine: 'ETHORNELL', version: null, activity: 'com.core.ethornell.EthornellActivity',
                 process: ':ethornell', role: 'GAME', packs: ['ethornell']],
                [engine: 'CMVS', version: null, activity: 'com.core.cmvs.CmvsActivity',
                 process: ':cmvs', role: 'GAME', packs: ['cmvs']],
                [engine: 'XSYS35', version: null, activity: 'com.core.xsys35.Xs35Activity',
                 process: ':xsys35', role: 'GAME', packs: ['xsystem']],
                [engine: 'XSYS4', version: null, activity: 'com.core.xsys4.Xs4Activity',
                 process: ':xsys4', role: 'GAME', packs: ['xsystem']],
                [engine: 'SYSTEMNNN', version: null, activity: 'com.tyranor.runtime.systemnnn.PlayerActivity',
                 process: ':systemnnn', role: 'GAME', packs: ['systemnnn']],
                [engine: 'CATSYSTEM2', version: null, activity: 'com.core.ocs2.Ocs2Activity',
                 process: ':ocs2', role: 'GAME', packs: ['ocs2']],
                [engine: 'MKXP_Z', version: null, activity: 'com.core.mkxp.MkxpActivity',
                 process: ':mkxp', role: 'GAME', packs: ['mkxp']],
            ]
        }

        static Map<String, List<String>> defaultPacks() {
            [
                siglus: ['libsiglus.so'],
                fvp: ['librfvp.so'],
                ethornell: ['libethornell.so'],
                krkrwgpu3: ['libkrkrwgpu3.so'],
                ijk: ['libijkffmpeg.so', 'libijksdl.so', 'libijkplayer.so'],
                xsystem: ['libxsystem35.so', 'libxsystem4.so', 'libSDL2x.so'],
                cmvs: ['libcmvs_android.so'],
                systemnnn: ['libsystemnnn.so'],
                sena: ['libsena.so'],
                ocs2: ['libcs2_player_android.so', 'libc++_shared.so'],
                mkxp: ['libmkxp-z.so', 'libSDL2_mkxp.so', 'libc++_shared.so'],
            ]
        }

        static List<Map<String, Object>> defaultManifestActivities() {
            Map<String, Map<String, Object>> unique = new LinkedHashMap<>()
            defaultCatalog().routes.each { route ->
                unique.putIfAbsent(route.activity, [name: route.activity, process: route.process, exported: 'false'])
            }
            defaultCatalog().auxiliary.each { entry ->
                unique.putIfAbsent(entry.activity, [name: entry.activity, process: entry.process, exported: 'false'])
            }
            new ArrayList(unique.values())
        }

        static String buildNativeSource(Map<String, List<String>> packs) {
            Map<String, String> constants = [
                siglus: 'PACK_SIGLUS',
                fvp: 'PACK_FVP',
                ethornell: 'PACK_ETHORNELL',
                krkrwgpu3: 'PACK_KRKRWGPU3',
                ijk: 'PACK_IJK',
                xsystem: 'PACK_XSYSTEM',
                cmvs: 'PACK_CMVS',
                systemnnn: 'PACK_SYSTEMNNN',
                sena: 'PACK_SENA',
                ocs2: 'PACK_OCS2',
                mkxp: 'PACK_MKXP',
            ]
            StringBuilder source = new StringBuilder()
            source << 'package com.core.nativeplugin\n\nobject NativeRuntimePack {\n'
            constants.each { id, name ->
                source << '    const val ' + name + ' = "' + id + '"\n'
            }
            source << '\n    val PACK_LIBRARIES: Map<String, List<String>> = mapOf(\n'
            packs.each { id, libraries ->
                String constant = constants.get(id) ?: 'PACK_' + id.toUpperCase()
                String names = libraries.collect { '"' + it + '"' }.join(', ')
                source << '        ' + constant + ' to listOf(' + names + '),\n'
            }
            source << '    )\n}\n'
            source.toString()
        }
    }
}
