package app.pocketcalc.mind

import app.pocketcalc.pet.Made
import app.pocketcalc.pet.Pinned

/** The models beside the one she talks with, pinned like it. */
enum class Sense(override val file: String, override val sha256: String, override val size: Long, override val made: List<Made>) : Pinned {
    /** Parakeet TDT 0.6B v3: speech to text. */
    HEARING("parakeet_tdt_0.6b_v3_5s_i8_stateful.litertlm", "66c5a74cf6c2c1d2b990901f6cece5bb53e3214dbceafa0989900a6f0eeb3504", 614_588_752, listOf(
        Made("parakeet_tdt_0.6b_v3_5s_i8_stateful_Google_Tensor_G5.litertlm", "67af330fd9b012d45f0a5f8af853a66be54310f2381f9a7a6eef21488540e2be", 722_972_848, "Tensor_G5"),
        Made("parakeet_tdt_0.6b_v3_5s_i8_stateful_Google_Tensor_G6.litertlm", "eb2b1287c98b817c8dbe836a4148fea08b727887489edb753a693ba0e83d205f", 761_676_464, "Tensor_G6"),
    )),

    /** EmbeddingGemma 2, everything: finds memories by what they mean, from words, sound or a picture. */
    SEARCH_ALL("embeddinggemma-2-740m.litertlm", "e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c", 484_622_336, listOf(
        Made("embeddinggemma-2-740m_Google_Tensor_G5.litertlm", "5b53d76c2c7c66d2dc6230ff158ea0033ac5939ac7cfcf827c3a22cdfc742a5e", 657_656_500, "Tensor_G5"),
        Made("embeddinggemma-2-740m_Google_Tensor_G6.litertlm", "ed0e4f413e705946eda544078d8bf5acf10fe5aee2946451c81919a1f59665e7", 615_713_460, "Tensor_G6"),
        Made("embeddinggemma-2-740m_MediaTek_MT6991.litertlm", "99e6a35b824b4f7ad4f7c7f20c59ba380aa90e0b4442aadfee3674230c6c7cca", 895_008_768, "MT6991"),
        Made("embeddinggemma-2-740m_MediaTek_MT6993.litertlm", "ed2a2554bfb6d7abcafd0e9e36ee2f8d7de82888e7ed0fc52dd144e65b171742", 864_681_984, "MT6993"),
    )),

    /** The same for words only. No longer downloaded, but used where it's already here. Both make the same vectors from words, so either can use the other's. */
    SEARCH("embeddinggemma-2-text-270m.litertlm", "2d079ee2f6f066b1f368e8d7c819f55214eaef1d0513b312321901f30ab286fb", 164_626_432, listOf(
        Made("embeddinggemma-2-text-270m_Google_Tensor_G5.litertlm", "f066663433a31a8228b46f3271d2714a3b72a341ed4563cbc6d90f2e3dd0162d", 166_007_264, "Tensor_G5"),
        Made("embeddinggemma-2-text-270m_Google_Tensor_G6.litertlm", "4cd282395a7b611ec8dec95160cd31a1f471a7b1cde1fc71717aa539c2a29883", 199_532_256, "Tensor_G6"),
        Made("embeddinggemma-2-text-270m_MediaTek_MT6991.litertlm", "7acc8e334d882216207c23b7a477179d5af530d67fd8e2cb50ab42d3457f90c0", 416_350_208, "MT6991"),
        Made("embeddinggemma-2-text-270m_MediaTek_MT6993.litertlm", "eff006451073498117f454c7ab27f274b5fe14a54af49be239e8f480ee49fa36", 385_925_120, "MT6993"),
    )),

    /** Phonon 31M: her voice, on every phone (Speech). It runs on the processor, as its makers advise. */
    VOICE("phonon_int8.litertlm", "b33a9a0d65acec36762db38a2bff6d899f4aab34b196bb56d89fab5665eabebe", 87_205_888, emptyList()),
}
