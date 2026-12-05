import hudson.model.Action
import hudson.model.CauseAction
import hudson.model.ParametersAction
import hudson.model.Queue
import hudson.model.StringParameterValue
import hudson.plugins.git.RevisionParameterAction

// Only this trusted-policy job: GitLab's candidate revision must not replace
// its fixed SCM checker revision. MR content is read separately with git show.
class PeachTalkMigrationQueueGuard extends Queue.QueueDecisionHandler {
    static void stripRevisionOverrides(List<Action> actions) {
        actions.removeAll { it instanceof RevisionParameterAction }
    }
    static List identity(List events) {
        def keys=events.collect { [it.mergeRequestIid.toString(),it.lastCommit] }.unique()
        if(keys.size()!=1 || !(keys[0][0] ==~ /[1-9][0-9]*/) || !(keys[0][1] ==~ /[0-9a-f]{40}/)) {
            throw new IllegalArgumentException('One exact MR revision is required')
        }
        return keys[0]
    }
    @Override
    boolean shouldSchedule(Queue.Task task,List<Action> actions) {
        if (!(task instanceof hudson.model.Job) || task.fullName!='peachtalk-migration-check') return true
        stripRevisionOverrides(actions)
        def hooks=actions.findAll { it instanceof CauseAction }.collectMany { it.causes }
            .findAll { it.class.name=='com.dabsquared.gitlabjenkins.cause.GitLabWebHookCause' }
        if(!hooks) return true
        def key=identity(hooks.collect { it.data })
        def original=actions.findAll { it instanceof ParametersAction }
        def values=original.collectMany { it.allParameters }.findAll { it.name!='MR_QUEUE_IDENTITY' }
        values.add(new StringParameterValue('MR_QUEUE_IDENTITY',key.join(':')))
        actions.removeAll(original)
        actions.add(new ParametersAction(values))
        return true
    }
}
def guard=new PeachTalkMigrationQueueGuard()
if(binding.hasVariable('installQueueGuard') && !binding.getVariable('installQueueGuard')) return guard
def handlers=Queue.QueueDecisionHandler.all()
def previous=handlers.findAll { it.class.name==guard.class.name }
handlers.add(guard)
previous.each { handlers.remove(it) }
println('PeachTalk MR queue guard installed; trusted checker SCM retained')
return guard
