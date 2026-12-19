package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.api.POCKETUNI_TOOL_ID
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 第二课堂模块领域层统一的授权等级、远程熔断与子账号配额守卫。
 */
@Singleton
class PocketUniAccessGuard @Inject constructor(
    private val licenseCoordinator: LicenseCoordinator,
    private val remoteGovernanceRepository: RemoteGovernanceRepository,
) {
    fun isAllowed(): Boolean = licenseCoordinator.canAccess(
        toolId = POCKETUNI_TOOL_ID,
        requiredTier = LicenseTier.STANDARD,
        scopeId = POCKETUNI_TOOL_ID,
        isRemoteDisabled = remoteGovernanceRepository.isToolDisabled(POCKETUNI_TOOL_ID),
    )

    fun requireAllowed(deniedMessage: String = DEFAULT_DENIED_MESSAGE): DomainError.Unauthorized? =
        if (isAllowed()) null else DomainError.Unauthorized(deniedMessage)

    fun maxAllowedAccounts(): Int {
        val unlocked = licenseCoordinator.state.value as? LicenseState.Unlocked ?: return 0
        return unlocked.entitlement.maxSubAccounts.coerceAtLeast(1)
    }

    fun observeAllowed(): Flow<Boolean> = combine(
        licenseCoordinator.state,
        remoteGovernanceRepository.disabledTools,
    ) { _, _ ->
        isAllowed()
    }.distinctUntilChanged()

    private companion object {
        val DEFAULT_DENIED_MESSAGE = PocketUniNativeErrorCodec.encode(
            PocketUniNativeErrorCodec.CODE_ACCESS_DENIED,
            "",
        )
    }
}
