// Run with Groovy from the repository root; Jenkins Script Console can evaluate
// the same source/test strings with policy supplied by GroovyShell.
def checkedPolicy = binding.hasVariable('policy') ? binding.getVariable('policy') :
    new GroovyShell().evaluate(new File('infra/ci/admin_trigger.groovy'))
assert checkedPolicy.sourceBuild([[_class: 'hudson.model.Cause$UserIdCause']]) == ''
assert checkedPolicy.sourceBuild([[_class: 'hudson.model.Cause$UpstreamCause',
    upstreamProject: 'peachtalk-dev-ci', upstreamBuild: 123]]) == '123'
assert checkedPolicy.sourceBuild([
    [_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'peachtalk-dev-ci', upstreamBuild: 124],
    [_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'peachtalk-dev-ci', upstreamBuild: 123]
]) == '124'
def rejected = [
    [],
    [[_class: 'org.jenkinsci.plugins.workflow.cps.replay.ReplayCause']],
    [[_class: 'com.dabsquared.gitlabjenkins.cause.GitLabWebHookCause']],
    [[_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'other', upstreamBuild: 123]],
    [[_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'peachtalk-dev-ci', upstreamBuild: 0]],
    [[_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'peachtalk-dev-ci', upstreamBuild: '../123']],
    [[_class: 'hudson.model.Cause$UserIdCause'], [_class: 'org.jenkinsci.plugins.workflow.cps.replay.ReplayCause']],
    [[_class: 'hudson.model.Cause$UpstreamCause', upstreamProject: 'peachtalk-dev-ci', upstreamBuild: 123],
     [_class: 'hudson.model.Cause$UserIdCause']]
]
rejected.each { causes ->
    boolean refused = false
    try { checkedPolicy.sourceBuild(causes) }
    catch (IllegalArgumentException expected) { refused = true }
    assert refused : "Unexpectedly accepted causes: ${causes}"
}
println('ADMIN_TRIGGER_POLICY_PASSED: 3 allowed / 8 rejected')
