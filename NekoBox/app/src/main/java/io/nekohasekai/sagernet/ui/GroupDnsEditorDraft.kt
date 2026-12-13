package io.nekohasekai.sagernet.ui

/** An unchanged inherited value stays inherited, even when the other tab is edited. */
internal class GroupDnsEditorDraft(
    dohOverride: String?,
    dohText: String,
    initialEnabled: Boolean,
    hostsOverride: String?,
    hostsText: String,
) {
    val doh = Field(dohOverride, dohText)
    val hosts = Field(hostsOverride, hostsText)
    var dohEnabled = initialEnabled

    private val initialDohEnabled = initialEnabled
    val enabledChange: Boolean? get() = dohEnabled.takeIf { it != initialDohEnabled }
    val hasChanges get() = doh.changed || hosts.changed || enabledChange != null

    internal class Field(private var savedOverride: String?, savedText: String) {
        private var baseline = savedText
        var text = savedText
            private set
        var lastSelection: Set<String>? = null
            private set
        private var hasUserInput = false
        private var explicitOverride = false

        val shouldDefaultPolicies: Boolean get() = !hasUserInput && savedOverride == null
        val overrideForSave: String? get() =
            if (explicitOverride || hasUserInput && text.trim() != baseline.trim()) text else savedOverride
        val changed: Boolean get() = overrideForSave?.trim() != savedOverride?.trim()
        val overrideChange: String? get() = overrideForSave.takeIf { changed }
        val isPreview: Boolean get() = !hasUserInput && savedOverride == null && text.isNotEmpty() && preview
        val canAutofill: Boolean get() = savedOverride == null && !hasUserInput && text.isBlank()
        private var preview = false

        fun autofill(value: String): Boolean {
            if (!canAutofill || value.isBlank()) return false
            baseline = value
            text = value
            preview = true
            return true
        }

        fun acceptPreview() {
            if (isPreview) explicitOverride = true
        }

        fun edit(value: String) {
            text = value
            lastSelection = null
            hasUserInput = true
            explicitOverride = false
        }

        fun clear() {
            edit("")
            explicitOverride = true
        }

        fun select(value: String, selection: Set<String>) {
            text = value
            lastSelection = selection
            hasUserInput = true
            explicitOverride = true
        }

        fun markSaved(value: String, override: String? = value) {
            savedOverride = override
            baseline = value
            text = value
            preview = false
            explicitOverride = false
        }
    }
}
