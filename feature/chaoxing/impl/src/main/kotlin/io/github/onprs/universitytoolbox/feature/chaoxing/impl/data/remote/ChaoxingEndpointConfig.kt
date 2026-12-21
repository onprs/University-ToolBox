package io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote

/**
 * 超星学习通官方服务端点配置，支持在测试中替换为 MockWebServer 地址。
 */
data class ChaoxingEndpointConfig(
    val passportBaseUrl: String = OFFICIAL_PASSPORT_BASE,
    val ssoBaseUrl: String = OFFICIAL_SSO_BASE,
    val mooc1ApiBaseUrl: String = OFFICIAL_MOOC1_API_BASE,
    val mooc2AnsBaseUrl: String = OFFICIAL_MOOC2_ANS_BASE,
    val mobilelearnBaseUrl: String = OFFICIAL_MOBILELEARN_BASE,
    val panYzBaseUrl: String = OFFICIAL_PAN_YZ_BASE,
    val captchaBaseUrl: String = OFFICIAL_CAPTCHA_BASE,
    val photoBaseUrl: String = OFFICIAL_PHOTO_BASE,
) {
    val mloginPageUrl: String get() = "$passportBaseUrl/mlogin"
    val loginPageUrl: String get() = "$passportBaseUrl/login"
    val fanyaLoginUrl: String get() = "$passportBaseUrl/fanyalogin"
    val createQrUrl: String get() = "$passportBaseUrl/createqr"
    val getAuthStatusV2Url: String get() = "$passportBaseUrl/getauthstatus/v2"
    val searchUnisUrl: String get() = "$passportBaseUrl/org/searchUnis"

    val userLogin4UnameUrl: String get() = "$ssoBaseUrl/apis/login/userLogin4Uname.do"
    val backClazzDataUrl: String get() = "$mooc1ApiBaseUrl/mycourse/backclazzdata"
    val visitInteractionUrl: String get() = "$mooc2AnsBaseUrl/visit/interaction"
    val courseListDataUrl: String get() = "$mooc2AnsBaseUrl/mooc2-ans/visit/courselistdata"

    val activeListUrl: String get() = "$mobilelearnBaseUrl/v2/apis/active/student/activelist"
    val getPptActiveInfoUrl: String get() = "$mobilelearnBaseUrl/v2/apis/active/getPPTActiveInfo"
    val getAttendInfoUrl: String get() = "$mobilelearnBaseUrl/v2/apis/sign/getAttendInfo"
    val newSignPreSignUrl: String get() = "$mobilelearnBaseUrl/newsign/preSign"
    val stuSignAjaxUrl: String get() = "$mobilelearnBaseUrl/pptSign/stuSignajax"
    val checkSignCodeUrl: String get() = "$mobilelearnBaseUrl/widget/sign/pcStuSignController/checkSignCode"

    /** 返回 `mobilelearn` 服务对应的 Origin（`scheme://host[:port]`），用于表单 POST 校验头。 */
    val mobilelearnOrigin: String get() = mobilelearnBaseUrl.trimEnd('/')

    val panUserValidUrl: String get() = "$panYzBaseUrl/api/token/uservalid"
    val panUploadUrl: String get() = "$panYzBaseUrl/upload"

    /** 生成用户头像地址。 */
    fun avatarUrl(uid: String, size: Int = DEFAULT_AVATAR_SIZE): String = "$photoBaseUrl/p/${uid}_$size"

    companion object {
        const val OFFICIAL_PASSPORT_BASE = "https://passport2.chaoxing.com"
        const val OFFICIAL_SSO_BASE = "https://sso.chaoxing.com"
        const val OFFICIAL_MOOC1_API_BASE = "https://mooc1-api.chaoxing.com"
        const val OFFICIAL_MOOC2_ANS_BASE = "https://mooc2-ans.chaoxing.com"
        const val OFFICIAL_MOBILELEARN_BASE = "https://mobilelearn.chaoxing.com"
        const val OFFICIAL_PAN_YZ_BASE = "https://pan-yz.chaoxing.com"
        const val OFFICIAL_CAPTCHA_BASE = "https://captcha.chaoxing.com"
        const val OFFICIAL_PHOTO_BASE = "https://photo.chaoxing.com"

        const val DEFAULT_CAPTCHA_ID = "GcXX5vewqE7DezKGlyvleKCnkTglvGpL"
        const val SIGN_CAPTCHA_ID = "Qt9FIw9o4pwRjOyqM6yizZBh682qN2TU"
        const val DEFAULT_REFER = "http%3A%2F%2Fi.mooc.chaoxing.com"
        const val DEFAULT_APP_TYPE = "15"
        const val DEFAULT_FID = "-1"
        const val DEFAULT_AVATAR_SIZE = 80

        const val MOBILE_WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
