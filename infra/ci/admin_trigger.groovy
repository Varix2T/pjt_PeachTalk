// Pure cause validation: no Jenkins controller APIs or script approvals required.
def sourceBuild(causes) {
    if (causes.size() == 1 && causes[0]._class == 'hudson.model.Cause$UserIdCause') {
        return '' // Manual recovery uses the latest completed SUCCESS build.
    }
    if (!causes || !causes.every { it._class == 'hudson.model.Cause$UpstreamCause' &&
        it.upstreamProject == 'peachtalk-dev-ci' }) {
        throw new IllegalArgumentException('Only dev-ci completion or a manual user run may deploy; Replay is rejected.')
    }
    // Jenkins can coalesce completion events while this job is queued.
    int latest = 0
    for (cause in causes) {
        String number = cause.upstreamBuild.toString()
        if (!(number ==~ /[1-9][0-9]*/)) {
            throw new IllegalArgumentException('Invalid upstream build number')
        }
        latest = Math.max(latest, Integer.parseInt(number))
    }
    return latest.toString()
}
return this
