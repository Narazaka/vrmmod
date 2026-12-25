package net.narazaka.vrmmod.vroidhub

import net.narazaka.vrmmod.vroidhub.SharePermission.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant

class VRoidHubSelectionTest {
    private fun model(id: String = "1", available: Boolean = true, user: String = "everyone", avatar: String? = null, r18: Boolean = false) = CharacterModel(
        id = id, is_other_users_available = available,
        license = CharacterModelLicense(characterization_allowed_user = user),
        latest_character_model_version = avatar?.let { CharacterModelVersion("9", "1.0", VrmMeta(avatarPermission = it)) },
        age_limit = AgeLimit(is_r18 = r18),
    )

    private fun cache(own: List<CharacterModel> = emptyList(), hearts: List<CharacterModel> = emptyList()) = ApiResponseCache(accountModels = own, hearts = hearts)

    @Test
    fun `both permissions are required`() {
        assertEquals(ALLOWED, sharePermission(model(), isOwn = true))
        assertEquals(ALLOWED, sharePermission(model(), isOwn = false))
        for (m in listOf(model(available = false), model(user = "author"), model(user = "everyone", avatar = "onlyAuthor"), model().copy(license = null))) {
            assertEquals(OWN_NOT_ALLOWED, sharePermission(m, isOwn = true))
            assertEquals(OTHERS_NOT_ALLOWED, sharePermission(m, isOwn = false))
        }
    }

    @Test
    fun `VRM 1_0 models are judged by their meta`() {
        assertTrue(model(user = "author", avatar = "everyone").allowsAvatarUseByEveryone())
        assertFalse(model(user = "everyone", avatar = "onlySeparatelyLicensedPerson").allowsAvatarUseByEveryone())
        val withoutMeta = CharacterModelVersion("9", "1.0", vrm_meta = null)
        assertTrue(model(user = "everyone").copy(latest_character_model_version = withoutMeta).allowsAvatarUseByEveryone())
        assertFalse(model(user = "author").copy(latest_character_model_version = withoutMeta).allowsAvatarUseByEveryone())
        val vrm0 = CharacterModelVersion("9", "0.0", VrmMeta(avatarPermission = "everyone"))
        assertFalse(model(user = "author").copy(latest_character_model_version = vrm0).allowsAvatarUseByEveryone())
    }

    @Test
    fun `R18 is either of the two age limits`() {
        assertTrue(model().copy(age_limit = AgeLimit(is_r18 = true)).isR18())
        assertTrue(model().copy(age_limit = AgeLimit(is_adult = true)).isR18())
        assertFalse(model().copy(age_limit = AgeLimit(is_r15 = true)).isR18())
        assertFalse(model().copy(age_limit = null).isR18())
    }

    @Test
    fun `recorded selection wins when it is for the same model`() {
        val recorded = VRoidHubSelection("1", isR18 = false, shareable = true)
        assertEquals(recorded, resolveSelection("1", recorded, null))
        for (shareable in listOf(false, null)) {
            val notShared = recorded.copy(shareable = shareable)
            assertEquals(notShared, resolveSelection("1", notShared, cache(own = listOf(model()))))
        }
    }

    @Test
    fun `record for another model is ignored`() {
        val recorded = VRoidHubSelection("2", isR18 = false, shareable = true)
        assertNull(resolveSelection("1", recorded, null))
        assertEquals(VRoidHubSelection("1", false, null),
            resolveSelection("1", recorded, ApiResponseCache(accountModels = listOf(model(available = false)))))
    }

    @Test
    fun `falls back to the cached model list`() {
        assertEquals(VRoidHubSelection("1", true, true), resolveSelection("1", null, cache(own = listOf(model(r18 = true)))))
        assertEquals(VRoidHubSelection("1", false, null), resolveSelection("1", null, cache(own = listOf(model(available = false)))))
        assertEquals(VRoidHubSelection("1", false, false), resolveSelection("1", null, cache(hearts = listOf(model(available = false)))))
        assertNull(resolveSelection("1", null, cache()))
        assertNull(resolveSelection("1", null, null))
    }

    @Test
    fun `own model that is also hearted is an own model`() {
        val notAllowed = listOf(model("2"), model(available = false))
        assertEquals(VRoidHubSelection("1", false, null), resolveSelection("1", null, cache(own = notAllowed, hearts = notAllowed)))
    }

    private fun minutesAgo(minutes: Long) = Instant.now().minusSeconds(minutes * 60).toString()

    /** The model could not be verified, so it is neither shared nor asked about. */
    private val unverified = SelectionJudgment(VRoidHubSelection("1", isR18 = true, shareable = null), needsAnswer = false)

    @Test
    fun `selected model is judged from the lists fetched just now`() {
        fun judge(lists: ApiResponseCache) = judgeSelection("1", lists.copy(fetchedAt = minutesAgo(0), accountId = "a"), "a")
        assertEquals(SelectionJudgment(VRoidHubSelection("1", false, true), needsAnswer = false), judge(cache(own = listOf(model()))))
        assertEquals(SelectionJudgment(VRoidHubSelection("1", true, true), needsAnswer = false), judge(cache(hearts = listOf(model(r18 = true)))))
        assertEquals(SelectionJudgment(VRoidHubSelection("1", false, null), needsAnswer = true), judge(cache(own = listOf(model(available = false)))))
        assertEquals(SelectionJudgment(VRoidHubSelection("1", true, null), needsAnswer = true), judge(cache(own = listOf(model(available = false, r18 = true)))))
        assertEquals(SelectionJudgment(VRoidHubSelection("1", false, false), needsAnswer = false), judge(cache(hearts = listOf(model(available = false)))))
    }

    @Test
    fun `selected model is unverified unless the lists were fetched just now`() {
        assertEquals(unverified, judgeSelection("1", null, "a"))
        for (fetchedAt in listOf("", "broken", minutesAgo(2), minutesAgo(7 * 24 * 60), minutesAgo(-60))) {
            for (own in listOf(model(), model(available = false)))
                assertEquals(unverified, judgeSelection("1", cache(own = listOf(own)).copy(fetchedAt = fetchedAt, accountId = "a"), "a"), fetchedAt)
        }
    }

    @Test
    fun `selected model is unverified unless the lists are those of the account`() {
        for ((listsAccountId, accountId) in listOf("a" to "b", "a" to "", "" to "a", "" to "")) {
            for (own in listOf(model(), model(available = false)))
                assertEquals(unverified, judgeSelection("1", cache(own = listOf(own)).copy(fetchedAt = minutesAgo(0), accountId = listsAccountId), accountId))
        }
    }

    @Test
    fun `selected model that is gone from the lists is unverified`() {
        val lists = cache(own = listOf(model("2")), hearts = listOf(model("3"))).copy(fetchedAt = minutesAgo(0), accountId = "a")
        assertEquals(unverified, judgeSelection("1", lists, "a"))
    }

    @Test
    fun `empty model id is never resolved`() {
        val recorded = VRoidHubSelection("", isR18 = false, shareable = true)
        assertNull(resolveSelection("", recorded, cache(own = listOf(model(id = "")), hearts = listOf(model(id = "")))))
    }
}
