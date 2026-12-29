package io.github.muserooms.ha

/** Steps of the first-time Home Assistant setup wizard. */
enum class HaSetupStep { URL, TOKEN, TEST, BUTTONS, DONE }

/** One item in the post-setup health-check checklist. */
data class HaCheckItem(val key: String, val ok: Boolean)

/** Pure state transitions and health-check rules for the HA setup wizard. */
object HaSetupWizard {
    /**
     * Advances from [step] to the next step:
     * - URL -> TOKEN
     * - TOKEN -> TEST
     * - TEST -> BUTTONS when [testOk] is true; TOKEN when [testOk] is false and [testHttpCode] is 401/403;
     *   URL for any other failure.
     * - BUTTONS -> DONE
     * - DONE -> DONE
     */
    fun next(step: HaSetupStep, testOk: Boolean? = null, testHttpCode: Int? = null): HaSetupStep = when (step) {
        HaSetupStep.URL -> HaSetupStep.TOKEN
        HaSetupStep.TOKEN -> HaSetupStep.TEST
        HaSetupStep.TEST -> when {
            testOk == true -> HaSetupStep.BUTTONS
            testOk == false && (testHttpCode == 401 || testHttpCode == 403) -> HaSetupStep.TOKEN
            else -> HaSetupStep.URL
        }
        HaSetupStep.BUTTONS -> HaSetupStep.DONE
        HaSetupStep.DONE -> HaSetupStep.DONE
    }

    /** True when the wizard has not been dismissed and either the token or buttons are still missing. */
    fun shouldOffer(hasToken: Boolean, buttonCount: Int, dismissed: Boolean): Boolean =
        !dismissed && (!hasToken || buttonCount <= 0)

    /** Produces the ordered setup health-check items: url, token, connection, buttons. */
    fun checklist(
        urlIsDefault: Boolean,
        hasToken: Boolean,
        lastTestOk: Boolean?,
        buttonCount: Int,
    ): List<HaCheckItem> = listOf(
        HaCheckItem("url", !urlIsDefault),
        HaCheckItem("token", hasToken),
        HaCheckItem("connection", lastTestOk == true),
        HaCheckItem("buttons", buttonCount > 0),
    )
}
