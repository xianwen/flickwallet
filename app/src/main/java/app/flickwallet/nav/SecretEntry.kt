package app.flickwallet.nav

fun Nav.openImport(replace: Boolean = false) = enterPhrase(Route.Import, replace)

fun Nav.openRekey(replace: Boolean = false) = enterPhrase(Route.Rekey, replace)

fun Nav.openBackup(end: Route.BackupEnd, words: List<String>) {
    enterPhrase(Route.Backup(end))
    secrets?.show(words)
}

fun Nav.openCheckPhrase(end: Route.BackupEnd) = enterPhrase(Route.CheckPhrase(end))

fun Nav.openPhraseView(groupId: Long) = enterPhrase(Route.PhraseView(groupId))
