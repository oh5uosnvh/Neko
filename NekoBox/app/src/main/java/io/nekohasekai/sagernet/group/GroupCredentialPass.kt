package io.nekohasekai.sagernet.group

/** One pass per snapshot/transaction. Skipped rows do not take a credential or need a write. */
internal class GroupCredentialPass(private val draft: CredentialDraft?) {
    internal class Ineligible : RuntimeException()
    private var next = 0

    fun visit(target: CredentialTarget): Boolean = when (target) {
        CredentialTarget.Blocked -> throw Ineligible()
        CredentialTarget.NotApplicable -> false
        is CredentialTarget.Writable -> {
            if (draft != null) target.write(draft[next])
            next++
            draft != null
        }
    }

    fun finish() {
        if (next == 0) throw Ineligible()
    }
}
