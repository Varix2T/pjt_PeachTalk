// Run in the Jenkins controller classloader with hookSource text bound.
import hudson.model.Action
import hudson.model.CauseAction
import hudson.model.Cause
import hudson.model.ParametersAction
import hudson.model.StringParameterValue
import hudson.plugins.git.RevisionParameterAction
def j=jenkins.model.Jenkins.get()
def guard=new GroovyShell(j.pluginManager.uberClassLoader,new Binding([installQueueGuard:false])).evaluate(hookSource)
def type=guard.class
def manual=new CauseAction(new Cause.UserIdCause())
def parameters=new ParametersAction(new StringParameterValue('keep','value'))
def actions=[manual,parameters,new RevisionParameterAction('a'*40)] as List<Action>
type.stripRevisionOverrides(actions)
assert actions==[manual,parameters]
assert type.identity([[mergeRequestIid:311,lastCommit:'a'*40]])==['311','a'*40]
assert type.identity([[mergeRequestIid:311,lastCommit:'a'*40],[mergeRequestIid:311,lastCommit:'a'*40]])==['311','a'*40]
for(events in [[],[[mergeRequestIid:0,lastCommit:'a'*40]],[[mergeRequestIid:311,lastCommit:'dev']],[[mergeRequestIid:311,lastCommit:'a'*40],[mergeRequestIid:312,lastCommit:'b'*40]]]) {
    boolean rejected=false
    try { type.identity(events) } catch(IllegalArgumentException expected) { rejected=true }
    assert rejected
}
def untouched=[new RevisionParameterAction('b'*40)] as List<Action>
assert guard.shouldSchedule(j.getItemByFullName('peachtalk-dev-ci'),untouched)
assert untouched.size()==1
println('MR_QUEUE_TESTS_PASSED: candidate revision removed, identity checked, other jobs preserved')
