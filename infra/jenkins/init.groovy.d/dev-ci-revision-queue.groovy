import hudson.model.Action
import hudson.model.CauseAction
import hudson.model.ParametersAction
import hudson.model.Queue
import hudson.model.StringParameterValue

// Controller startup hook. Scope is one existing job; auth/webhook verification
// remains in the GitLab plugin. Only built-in actions are persisted in queue.xml.
class PeachTalkRevisionQueueGuard extends Queue.QueueDecisionHandler {
    final String jobName
    PeachTalkRevisionQueueGuard(String jobName = 'peachtalk-dev-ci') {
        this.jobName = jobName
    }

    @Override
    boolean shouldSchedule(Queue.Task task, List<Action> actions) {
        if (!(task instanceof hudson.model.Job) || task.fullName != jobName) return true
        def hooks = actions.findAll { it instanceof CauseAction }.collectMany { it.causes }
            .findAll { it.class.name == 'com.dabsquared.gitlabjenkins.cause.GitLabWebHookCause' }
        if (!hooks) return true // Manual runs and other jobs retain existing behavior.
        def shas = hooks.collect { it.data.after }.unique()
        if (shas.size() != 1 || !(shas[0] ==~ /[0-9a-f]{40}/) || shas[0] == '0' * 40) {
            throw new IllegalArgumentException('dev-ci push must contain one valid commit SHA')
        }
        def original = actions.findAll { it instanceof ParametersAction }
        def values = original.collectMany { it.allParameters }
            .findAll { it != null && it.name != 'GITLAB_QUEUE_SHA' }
        values.add(new StringParameterValue('GITLAB_QUEUE_SHA', shas[0]))
        actions.removeAll(original)
        actions.add(new ParametersAction(values))
        return true
    }
}

def guard = new PeachTalkRevisionQueueGuard()
// Tests compile the real hook with registration disabled, then use isolated jobs.
if (binding.hasVariable('installQueueGuard') && !binding.getVariable('installQueueGuard')) return guard
def handlers = Queue.QueueDecisionHandler.all()
def previous = handlers.findAll { it.class.name == guard.class.name }
handlers.add(guard)
previous.each { handlers.remove(it) }
println('PeachTalk dev-ci revision queue guard installed')
return guard
