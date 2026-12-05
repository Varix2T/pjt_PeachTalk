// Run in Jenkins Script Console with hookSource (the startup hook text).
// Creates ONE isolated, deployment-free job; never modifies production jobs.
import hudson.model.*
import org.jenkinsci.plugins.workflow.job.WorkflowJob
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition

def j = jenkins.model.Jenkins.get()
String testName = 'peachtalk-queue-regression-20261112'
assert j.getItemByFullName(testName) == null : 'Test job already exists; inspect it instead of overwriting'
def guard = new GroovyShell(j.pluginManager.uberClassLoader,
    new Binding([installQueueGuard:false])).evaluate(hookSource)
def isolatedGuard = guard.class.getConstructor(String).newInstance(testName)
def branchClass = j.pluginManager.uberClassLoader.loadClass('com.dabsquared.gitlabjenkins.action.BranchQueueAction')
def source = j.getItemByFullName('peachtalk-dev-ci')
def a = source.getBuildByNumber(125).causes.find { it.class.name.endsWith('GitLabWebHookCause') }
def b = source.getBuildByNumber(126).causes.find { it.class.name.endsWith('GitLabWebHookCause') }
assert a.data.after != b.data.after
def job = j.createProject(WorkflowJob, testName)
job.description = 'Isolated queue regression: no checkout, credentials, shell, or deployment'
job.definition = new CpsFlowDefinition('''pipeline {
    agent none
    options { disableConcurrentBuilds() }
    parameters {
        string(name:'GITLAB_QUEUE_SHA', defaultValue:'')
        booleanParam(name:'BUILD_SERVICE_IMAGES', defaultValue:false)
    }
    stages {
        stage('Verify exact event') {
            steps {
                script {
                    assert params.GITLAB_QUEUE_SHA == env.gitlabAfter
                    assert params.BUILD_SERVICE_IMAGES == false
                    currentBuild.description = params.GITLAB_QUEUE_SHA
                    echo "QUEUE_REVISION_PASSED: ${params.GITLAB_QUEUE_SHA}"
                }
                sleep time: 10, unit: 'SECONDS'
            }
        }
    }
}''', true)
job.save()
def actions = { cause -> [new CauseAction(cause), branchClass.getConstructor(String).newInstance('dev'),
    new ParametersAction(new BooleanParameterValue('BUILD_SERVICE_IMAGES',false))] as Action[] }

// Existing plugin behavior: distinct commits collapse while waiting.
def beforeA = job.scheduleBuild2(30, actions(a))
def beforeB = job.scheduleBuild2(30, actions(b))
assert beforeA == beforeB
assert j.queue.items.count { it.task == job } == 1
assert j.queue.cancel(job)
println('BASELINE_REPRODUCED: two commits folded into one item')

// Test the hook in isolation, including out-of-scope/manual preservation.
def manual = [new CauseAction(new Cause.UserIdCause())] as List<Action>
assert isolatedGuard.shouldSchedule(job,manual) && manual.size() == 1
def untouched = actions(a).toList()
assert isolatedGuard.shouldSchedule(source,untouched)
assert !untouched.find { it instanceof ParametersAction }.getParameter('GITLAB_QUEUE_SHA')
Queue.QueueDecisionHandler.all().add(isolatedGuard)
try {
    def afterA = job.scheduleBuild2(5, actions(a))
    def afterB = job.scheduleBuild2(5, actions(b))
    def duplicate = job.scheduleBuild2(5, actions(a))
    assert afterA != afterB
    assert duplicate == afterA
    assert j.queue.items.count { it.task == job } == 2
    j.queue.save() // Only built-in ParametersAction/StringParameterValue persisted.
    println('QUEUE_TEST_PASSED: distinct SHA = 2 items; duplicate SHA = same item')
} finally {
    Queue.QueueDecisionHandler.all().remove(isolatedGuard)
}
println("Verify both ${testName} builds finish SUCCESS and retain their own SHA")
