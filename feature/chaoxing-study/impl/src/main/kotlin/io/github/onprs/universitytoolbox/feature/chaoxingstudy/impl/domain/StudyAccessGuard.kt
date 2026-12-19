package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 学习通课程学习与 AI 题库领域层统一的授权与远程熔断守卫。
 */
@Singleton
class StudyAccessGuard @Inject constructor(
    private val licenseCoordinator: LicenseCoordinator,
    private val remoteGovernanceRepository: RemoteGovernanceRepository,
) {
    fun isAllowed(): Boolean = licenseCoordinator.canAccess(
        toolId = CHAOXING_STUDY_TOOL_ID,
        requiredTier = LicenseTier.PRO,
        scopeId = CHAOXING_STUDY_TOOL_ID,
        isRemoteDisabled = remoteGovernanceRepository.isToolDisabled(CHAOXING_STUDY_TOOL_ID),
    )

    fun requireAllowed(deniedMessage: String = DEFAULT_DENIED_MESSAGE): DomainError.Unauthorized? =
        if (isAllowed()) null else DomainError.Unauthorized(deniedMessage)

    fun observeAllowed(): Flow<Boolean> = combine(
        licenseCoordinator.state,
        remoteGovernanceRepository.disabledTools,
    ) { _, _ ->
        isAllowed()
    }.distinctUntilChanged()

    private companion object {
        const val DEFAULT_DENIED_MESSAGE = "当前授权未解锁学习通课程学习模块（需 PRO 及以上）"
    }
}
