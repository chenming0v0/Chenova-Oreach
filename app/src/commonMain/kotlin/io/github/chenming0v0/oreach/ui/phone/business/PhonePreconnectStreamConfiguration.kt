// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfigurationState

internal fun PhoneUiState.preconnectStreamConfiguration(target: SavedDevice?, inspectCurrentAttempt: Boolean = false) =
    PreconnectStreamConfigurationState(
        snapshot = { snapshot }, target = target, inspectCurrentAttempt = inspectCurrentAttempt,
        available = { actions != null }, refresh = { actions?.state?.value?.let(::applySnapshot) },
        dispatch = { action, result -> perform(action, onResult = result) },
    )
