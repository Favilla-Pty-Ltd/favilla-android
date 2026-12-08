// The quantum-safe vault's public lock, against the KEY's own vector (favilla-key-firmware
// harness/pqsb_split/vectors.json at 30bf0f5; level 64, lock 7 of the public BIP-39 test words:
// never fund it). The same checks as the iPhone app's btctests (vaultChecks). Firmware issue #116 stage 1.
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultTest {
    private val fvpl = ("4656504c01400700000004debc4ad21dcbbe397615697d360bbdced4e5abb8720a0c35782ad49df990d2021f6341322c2e51188997af382a180aa83e" +
        "7857e496c751efeeb9afb428652fa14f060677d8136ac7bf3ca25b0d3c690275b3f3542d21a53c13f6cea794806edab3080cc0799a25851a139def2e" +
        "3ba1185be990f68e7c9c954460262245769cc975c49a1429e6b4f5f464b0670b73fee833b832df2b7b5f725df1d8bee34218704286029ed8ede0d210" +
        "7e9ddfc61198464ed217a6fb77a97db63d8ea45c8e91756afa945f12ce5af8f2400f5a2598f16e39fbce923d66b3275a587c0d910de31cb93012f37f" +
        "82a865ebfe766867e2baa95cb97f862d2ccbaa61f70ddbb37ea5cc17db76d111080ab0840b1e519cd4e9cb25cc568bf1080cd629a020c1c4d4c67140" +
        "b3693fccfc6ad7047cf0d9bae2065d351ebdadf1d9da2d40f0cbfabc684cbdc3d93bc914909e094eb647cc9f52d7485be74d204317142aa7dc3da348" +
        "d89eda5304e68498dd4622dd596f1d72d599762f97fc2317e9bc6f9878be06efcac8a3a308ac0ecded319ba8a75d0de70646480a9784e315de153fec" +
        "bc06e3793f74fbe1fccea1306681365dbd2c7aa7c06971beb4a807928a4a9896bea69c0785000ada43a9c446d31b28cdabdc9b64399e6792f20565a8" +
        "c0053904d56bc655c40badb7fb4f8a11a94af1c5da425fd09b12ed3faa38403a2f163da7ffe44636a34d097669571d7bcced8a11bb9a74bf71bd45f8" +
        "3901671ccb4fc341e00f34bbc3f00a80bbbfe92dc11f8e322709b9972798f40a7083b4560b4b78648777c621cb0ad3250fd6dcf923cc65a0afbba412" +
        "84d4c793c9f00392dec308afc4172242f7e20288cc32b622584eea7938c833d59e0e8efddcd4b13941512616ad30bc5b9b095d82ad9ebc3f0e930434" +
        "67edfea1d912302a9ed3e97ca8ac0e99b8dec1b3eba35fc908898020ec12634889260f2f2ffc747bac0ada59434a9fd007e0fb4a9c7b2ea973a41cca" +
        "f9ae16719e889ae5a84550e27b1ff32e5b4ade9d9c7f32532a98df93ab005f1a9e26cf9ec16ece37b104772e473d829ee321d7e33191b9397efb5e55" +
        "b29767d8dda0cc14bc5196832c749099394a909a456ef0a0cfddb9657dbd319418dad3c3a096cd0cf08255c6bfcaf93219d177413f2c7f2928c23cbb" +
        "e8bf9a7fd4d09c4069cecba63caadc4963e3f3941b1dd44c73c875ea393feed63a2ae73dea795ffa8b008f524378851565e933f5ceb30eac617401f4" +
        "cca24ac91a26d6c126edbc19a1c01b32f252a04200ebb80539b3f8e88d8bb495dd093fbccbdd22cf30ff5073852848aa774b7ab4f59435de6b7eaa80" +
        "9930313019ac8cb853593e066fa595740e1797f0681e337d0cee53b2d746341d09bc52f5cbe1edb61dc2e4720ff444d9ff941ae7620dc8d9c9d43de9" +
        "3d3c0b3a5f39cb9f3bb9d19b555a1402932f263bc27398d48f4a33b748c54d62f8a61ff5cb698ac9bd0333c43d52b7ef779c56a5c0242129bd6343f0" +
        "66d8098832c96fc43270ddbe54348402350001dc73bb1138044996e5caf922ac8bca81504b0b79f90f5fb5c1220c9209a5953552bd395dffa2b9dad2" +
        "a5c69cc7386de4a270b623185c116f4782e303ef861d2731a6db9d68adf7a14d6a239e224dce5f056c3d84900b301ac637862daf27a6c31e19e1b0e3" +
        "9638dbee394218d4344b832f5f84d117da5479cb7da2881307a204bf497f1e816470c52216b09af5c333c31f7b459a184466621a8fc979883c483a44" +
        "7656aeaf9a970d7836c73675a42357b935fd9210e12c1d531a413a6155b49bdf481055d52a0940039443e9e4d3bb1a4c6a676ab95978a80780469e0f" +
        "be9e3e94cf834be0bc9e72622658dfaa5f98a90f2708b4e11f4f852cf615babefbf8c1a83256c0c1ae47db154ff604985429786c67a40adf3450201f" +
        "86c4093c2c2675344fd533f0bf4987ba72c3eb06e419fc303d7210ac6500a82e6925afedba6dba59cb6407076378b90c1b44b7817246585f32e7a652" +
        "e79b65f183a67a415e55c3d34beddcb8a31150a970c7a75f9e18d5ae88aa00253533eb4a59a3d5499438b17af39d35a8da6a8ae5720348bd7402ebfc" +
        "98d3cffe84b367f6fcebee1d7ab99352ed26cd8ac39aee46d7532e7615b9230c820c316d385c110144155560a72d2ef8538bb98777888c058033bb50" +
        "ff9a498d7fc27ff0c4efb0908d3b3e3131a2c5b097b6004c7bca876c3a357ed87f6f5c45a29ea1083fc187f4f2adca94ec39e27df841b6633c942244" +
        "9a81a490f82e4d92ab866898d7054d1d2c2fd9f071f420d0e4d0b0e3396593a1ddcd2fd702949902c8423206a9f098418f4c0271d152e29e2301dfcc" +
        "ba56e6d40192d3878955040110d6df4dfbce03921f958d0cb706fe0f219cf25405faf466f35fd7072f3730fb86e404415b1637376b07997e7a074c76" +
        "03dda8ff10b21206615086ba935d00dbc2a94e2ed2013e44d6a0ae9e032d4bdb836ee005132bd435d58b07e49cc90e433d077aa6e4545a0300a410f8" +
        "e5cc5601f84d06ffee160055ac490778c801737180b7b9f80359fe39c9775003c64c4a275e1504e3246fc495e104f6e4279a8e5e06e4aafcb7029e06" +
        "435fdfb329b6049224d534bfdb02f621f4e372ef0314df77f8bb4e06162be91457a902dee090471ef701a887de77c7c604ad457549ed730410608b68" +
        "70c905de26692afbf9055d65c4384af3075eac0ccb48b4020bc99a6f2345074ba91d92a1ad046301c98150990478ff430bbe6301299a74044ecf03ad" +
        "10519c6d5b0008fc2322270f04c217fa2d4330022bc9c405f01107ad2df1de152f02a550464a332b0578ba1273941c0542cd207d9f01071226b11af1" +
        "5303f42e7fa51743052ac3ae0d00ee0088aba67f442607c89cbf6202c7062a2fd7000b5f05ab7835d47a0d01c5de37971cba015c73c7e0aa210592b2" +
        "889c4624003c6ee1a3cb3800f5eaf84251e9042e12ddee71250693ae5e1b2df6024212dc09c87f034004e3d5090305c339098903a80023b226ca3989" +
        "02c039aaffa5a80678b5311db06806c65aa5593aca00c1bee4112e9d0258c7e4203a44037993947bd90800765c00660e65").unhex()
    private val script = ("142c2fd9f071f420d0e4d0b0e3396593a1ddcd2fd7143c9422449a81a490f82e4d92ab866898d7054d1d14a29ea1083fc187f4f2adca94ec39e27df8" +
        "41b6631431a2c5b097b6004c7bca876c3a357ed87f6f5c45148033bb50ff9a498d7fc27ff0c4efb0908d3b3e3114385c110144155560a72d2ef8538b" +
        "b98777888c0514ed26cd8ac39aee46d7532e7615b9230c820c316d147402ebfc98d3cffe84b367f6fcebee1d7ab993521459a3d5499438b17af39d35" +
        "a8da6a8ae5720348bd14a31150a970c7a75f9e18d5ae88aa00253533eb4a1432e7a652e79b65f183a67a415e55c3d34beddcb814ba6dba59cb640707" +
        "6378b90c1b44b7817246585f1472c3eb06e419fc303d7210ac6500a82e6925afed143450201f86c4093c2c2675344fd533f0bf4987ba143256c0c1ae" +
        "47db154ff604985429786c67a40adf145f98a90f2708b4e11f4f852cf615babefbf8c1a81480469e0fbe9e3e94cf834be0bc9e72622658dfaa142a09" +
        "40039443e9e4d3bb1a4c6a676ab95978a8071435fd9210e12c1d531a413a6155b49bdf481055d5143c483a447656aeaf9a970d7836c73675a42357b9" +
        "1416b09af5c333c31f7b459a184466621a8fc9798814da5479cb7da2881307a204bf497f1e816470c5221419e1b0e39638dbee394218d4344b832f5f" +
        "84d117144dce5f056c3d84900b301ac637862daf27a6c31e1482e303ef861d2731a6db9d68adf7a14d6a239e2214a2b9dad2a5c69cc7386de4a270b6" +
        "23185c116f47144b0b79f90f5fb5c1220c9209a5953552bd395dff14350001dc73bb1138044996e5caf922ac8bca815014bd6343f066d8098832c96f" +
        "c43270ddbe5434840214cb698ac9bd0333c43d52b7ef779c56a5c024212914932f263bc27398d48f4a33b748c54d62f8a61ff514c9d43de93d3c0b3a" +
        "5f39cb9f3bb9d19b555a140214cbe1edb61dc2e4720ff444d9ff941ae7620dc8d9140e1797f0681e337d0cee53b2d746341d09bc52f5146b7eaa8099" +
        "30313019ac8cb853593e066fa5957414cbdd22cf30ff5073852848aa774b7ab4f59435de14f252a04200ebb80539b3f8e88d8bb495dd093fbc146174" +
        "01f4cca24ac91a26d6c126edbc19a1c01b3214ea795ffa8b008f524378851565e933f5ceb30eac1463e3f3941b1dd44c73c875ea393feed63a2ae73d" +
        "1428c23cbbe8bf9a7fd4d09c4069cecba63caadc4914a096cd0cf08255c6bfcaf93219d177413f2c7f2914394a909a456ef0a0cfddb9657dbd319418" +
        "dad3c3147efb5e55b29767d8dda0cc14bc5196832c74909914c16ece37b104772e473d829ee321d7e33191b939145b4ade9d9c7f32532a98df93ab00" +
        "5f1a9e26cf9e1473a41ccaf9ae16719e889ae5a84550e27b1ff32e142ffc747bac0ada59434a9fd007e0fb4a9c7b2ea914b8dec1b3eba35fc9088980" +
        "20ec12634889260f2f140e93043467edfea1d912302a9ed3e97ca8ac0e9914dcd4b13941512616ad30bc5b9b095d82ad9ebc3f14f7e20288cc32b622" +
        "584eea7938c833d59e0e8efd14afbba41284d4c793c9f00392dec308afc4172242140b4b78648777c621cb0ad3250fd6dcf923cc65a014bbbfe92dc1" +
        "1f8e322709b9972798f40a7083b4561471bd45f83901671ccb4fc341e00f34bbc3f00a8014ffe44636a34d097669571d7bcced8a11bb9a74bf14a94a" +
        "f1c5da425fd09b12ed3faa38403a2f163da714f20565a8c0053904d56bc655c40badb7fb4f8a111485000ada43a9c446d31b28cdabdc9b64399e6792" +
        "14bd2c7aa7c06971beb4a807928a4a9896bea69c0714de153fecbc06e3793f74fbe1fccea1306681365d1408ac0ecded319ba8a75d0de70646480a97" +
        "84e31514d599762f97fc2317e9bc6f9878be06efcac8a3a314dc3da348d89eda5304e68498dd4622dd596f1d7214909e094eb647cc9f52d7485be74d" +
        "204317142aa7141ebdadf1d9da2d40f0cbfabc684cbdc3d93bc91414d4c67140b3693fccfc6ad7047cf0d9bae2065d35140b1e519cd4e9cb25cc568b" +
        "f1080cd629a020c1c4142ccbaa61f70ddbb37ea5cc17db76d111080ab084143012f37f82a865ebfe766867e2baa95cb97f862d1498f16e39fbce923d" +
        "66b3275a587c0d910de31cb9143d8ea45c8e91756afa945f12ce5af8f2400f5a2514ede0d2107e9ddfc61198464ed217a6fb77a97db614b832df2b7b" +
        "5f725df1d8bee34218704286029ed814769cc975c49a1429e6b4f5f464b0670b73fee83314139def2e3ba1185be990f68e7c9c9544602622451421a5" +
        "3c13f6cea794806edab3080cc0799a25851a14060677d8136ac7bf3ca25b0d3c690275b3f3542d014f797a015179a988014e7a7a01527aa688015179" +
        "7a015379a98801507a51937a01547aa6880153797a015579a98801527a52937a01567aa6880155797a015779a98801547a53937a01587aa68801577a" +
        "7a015879a988015a7a7a015b79a988015d7a7a015e79a98801607a7a016179a98801637a7a016479a9886d6d6d6d6d6d6d6d6d6d6d6d6d6d6d6d6d6d" +
        "6d6d6d6d6d6d6d6d6d6d6d6d6d6d6d785379ad537982013a8878adabadad785379ad537982013b8878adabadad785379ad537982013b8878adabadad" +
        "785379ad537982013b8878adabadad785379ad537982013b8878adabadad785379ad537982013b8878adabadad785379ad537982013b8878adabadad" +
        "785379ad537982013b8878adabadad785379ad537982013b8878adabadad21021f6341322c2e51188997af382a180aa83e7857e496c751efeeb9afb4" +
        "28652fa1ac").unhex()
    private val program = "04debc4ad21dcbbe397615697d360bbdced4e5abb8720a0c35782ad49df990d2".unhex()
    private val address = "bc1qqn0tcjkjrh9muwtkz45h6dsthh8dfedthpeq5rp40q4df80ejrfqy6jpjq"
    private val offsets = listOf(0, 1828, 1843, 1858, 1873, 1888, 1903, 1918, 1933, 1948)

    private fun refused(raw: ByteArray, levels: Set<Int> = setOf(64, 80)): VaultLock.Problem? =
        try { VaultLock.read(raw, levels); null } catch (e: VaultLock.Refused) { e.problem }
    private fun changed(at: Int, to: (Int) -> Int) = fvpl.copyOf().also { it[at] = to(it[at].toInt()).toByte() }

    @Test fun lock() {
        assertEquals(VaultLock.LENGTH, fvpl.size)
        val lock = VaultLock.read(fvpl, setOf(64))
        assertEquals(64, lock.level); assertEquals(7L, lock.index)
        assertEquals(1985, lock.script.size)
        assertArrayEquals(script, lock.script)
        assertArrayEquals(program, lock.program)
        assertEquals(offsets, lock.codes)
        assertEquals(address, lock.address)
        assertArrayEquals(bytesOf(0x00, 0x20) + program, lock.scriptPubKey)
    }

    // V2, the lock with tags (firmware issue #122): the KEY's vector, the same file as the iPhone app's
    // BitcoinCore/Vectors/pqsb_tags.json (harness/pqsb_split/vectors_tags.json, level 64, level byte 0xC0).
    private val tags: String by lazy { javaClass.getResource("/pqsb_tags.json")!!.readText() }
    private fun field(name: String): String = Regex("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").find(tags)!!.groupValues[1]

    @Test fun lockV2() {
        val raw = field("fvpl_hex").unhex()
        assertEquals(VaultLock.TAG_LENGTH, raw.size); assertEquals(3127, raw.size)
        val lock = VaultLock.read(raw, setOf(0xC0))
        assertEquals(0xC0, lock.levelByte); assertEquals(64, lock.level); assertEquals("V2", lock.version)
        assertEquals(113, lock.n); assertEquals(8, lock.h); assertEquals(7L, lock.index)
        assertEquals(2686, lock.script.size)
        assertArrayEquals(field("script_hex").unhex(), lock.script)
        assertArrayEquals(field("program_hex").unhex(), lock.program)
        assertEquals(listOf(0, 2544, 2559, 2574, 2589, 2604, 2619, 2634, 2649), lock.codes)
        assertEquals(field("address"), lock.address)
        // Not taken where only a KEY's levels are: V2 waits for its bench (firmware issue #121).
        assertEquals(VaultLock.Problem.LEVEL, refused(raw, VaultLock.keyLevels))
        assertEquals(VaultLock.Problem.LEVEL, refused(raw, setOf(64, 80, 88)))
        assertEquals(VaultLock.Problem.COUNT, refused(raw.copyOf().also { it[5] = 64 }, setOf(64)))
        assertEquals(VaultLock.Problem.MISMATCH, refused(raw.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() }, setOf(0xC0)))
        assertEquals(VaultLock.Problem.LENGTH, refused(raw.copyOf(raw.size - 1), setOf(0xC0)))
        assertEquals("V1", VaultLock.read(fvpl, setOf(64)).version)
        assertEquals(Math.pow(2.0, 27.46), VaultLock.expectedTries(80, true), 1.0)
        assertEquals(256.0, VaultLock.expectedTries(88, true) / VaultLock.expectedTries(80, true), 0.001)
    }

    @Test fun refusals() {
        assertEquals(VaultLock.Problem.LEVEL, refused(fvpl, VaultLock.keyLevels))
        // Level 88 (firmware 7d098c9): the same lock at 88 has its own script and so its own address.
        val lock = VaultLock.read(fvpl, setOf(64))
        for (level in listOf(80, 88)) {
            val at = changed(5) { level }
            assertEquals(VaultLock.Problem.MISMATCH, refused(at, VaultLock.keyLevels))
            val script = VaultLock.script(lock.commitments, lock.pub, VaultLock.layouts.getValue(level)).first
            java.security.MessageDigest.getInstance("SHA-256").digest(script).copyInto(at, 10)
            val l2 = VaultLock.read(at)
            assertEquals(level, l2.level); assertEquals(lock.script.size, l2.script.size)
            assert(!l2.program.contentEquals(lock.program)); assert(l2.address != lock.address)
        }
        assertEquals(VaultLock.Problem.LENGTH, refused(fvpl.copyOf(fvpl.size - 1)))
        assertEquals(VaultLock.Problem.LENGTH, refused(fvpl + bytesOf(0)))
        assertEquals(VaultLock.Problem.VERSION, refused(changed(4) { 2 }))
        assertEquals(VaultLock.Problem.COUNT, refused(changed(75) { 78 }))
        assertEquals(VaultLock.Problem.MISMATCH, refused(changed(100) { it xor 1 }))
        assertEquals(VaultLock.Problem.MISMATCH, refused(changed(50) { it xor 1 }))
        assertEquals(VaultLock.Problem.MISMATCH, refused(changed(20) { it xor 1 }))
        assertEquals(VaultLock.Problem.NOT_A_LOCK, refused(changed(0) { 0x41 }))
    }
}
