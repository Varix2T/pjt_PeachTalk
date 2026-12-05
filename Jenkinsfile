// Linux agent requirements and first-run validation: infra/ci/README.md
pipeline {
    agent { label 'peachtalk-ci' }
    options {
        gitLabConnection('gitlab-peachtalk-status')
        copyArtifactPermission('peachtalk-ec2-ci')
        skipDefaultCheckout(true)
        disableConcurrentBuilds()
        skipStagesAfterUnstable()
        timeout(time: 60, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '15', artifactNumToKeepStr: '5'))
    }
    parameters {
        string(name: 'GITLAB_QUEUE_SHA', defaultValue: '',
            description: 'Automatically assigned by the controller queue guard; leave empty for manual runs.')
    }
    stages {
        stage('Checkout') {
            steps {
                deleteDir()
                script {
                    def checkoutResult = checkout scm
                    String actualSha = sh(returnStdout: true, script: 'git rev-parse HEAD').trim()
                    if (!(actualSha ==~ /[0-9a-f]{40}/) || checkoutResult.GIT_COMMIT != actualSha) {
                        error('SCM revision does not match the checked-out source; status reporting stopped.')
                    }
                    // Keep GitLab status tied to the triggering event revision.
                    if (env.gitlabAfter && params.GITLAB_QUEUE_SHA != env.gitlabAfter) {
                        error('Queue revision guard is missing or mismatched; inspect the controller startup hook.')
                    }
                    if (env.gitlabAfter && env.gitlabAfter != actualSha) {
                        error('GitLab event SHA differs from checkout; do not report another revision.')
                    }
                    if (env.JOB_NAME == 'peachtalk-ec2-ci') {
                        error('ec2-ci must use Jenkinsfile.admin-deploy; configure the SCM script path first.')
                    }
                    env.GITLAB_STATUS_SHA = actualSha
                    // Serial builds + a job-specific context keep other jobs separate.
                    env.GITLAB_STATUS_CONTEXT = "jenkins/${env.JOB_NAME}"
                    updateGitlabCommitStatus name: env.GITLAB_STATUS_CONTEXT, state: 'running'
                }
                script {
                    env.CI_PROJECT = sh(returnStdout: true, script: '''
                        printf '%s' "$JENKINS_URL:$JOB_NAME:$BUILD_NUMBER" | sha256sum | cut -c1-20
                    ''').trim()
                    env.CI_PROJECT = "peachtalk-ci-${env.CI_PROJECT}"
                }
                sh 'mkdir -p .ci-state; git rev-parse HEAD > .ci-state/source-sha.txt'
            }
        }
        stage('Migration policy preflight') {
            steps {
                sh '''python_base="$(python3.11 -c 'import os,sys; print(os.path.realpath(sys.executable))')"
"$python_base" -m venv .ci-state/migration-venv
.ci-state/migration-venv/bin/python -m pip install --disable-pip-version-check -r infra/ci/requirements-migration.txt
.ci-state/migration-venv/bin/python infra/ci/check_migration_policy.py --rehearse-data --head "$(git rev-parse HEAD)" --target "$(git rev-parse HEAD^1)"
'''
            }
        }
        stage('Validate environment and Compose') {
            steps {
                sh 'bash infra/ci/run.sh preflight'
                sh 'python3.11 -m unittest discover -s infra/ci -p test_service_delivery.py'
                sh 'python3.11 -m unittest discover -s infra/ci -p test_ssh_service_gate.py'
                sh 'python3.11 -m unittest discover -s infra/ci -p test_deploy_backend.py'
            }
        }
        stage('Start isolated test database') {
            steps { sh 'bash infra/ci/run.sh start' }
        }
        stage('Backend tests') {
            steps { sh 'bash infra/ci/run.sh backend' }
        }
        stage('AI tests') {
            steps { sh 'bash infra/ci/run.sh ai' }
        }
        stage('Service image build') {
            steps { sh 'python3.11 infra/ci/service_images.py' }
        }
        stage('Admin web checks and build') {
            steps { sh 'bash infra/ci/admin_web.sh build' }
        }

    }
    post {
        always {
            script {
                if (fileExists('infra/ci/run.sh') && env.CI_PROJECT) {
                    int cleanupStatus = sh(returnStatus: true, script: 'bash infra/ci/run.sh cleanup')
                    if (cleanupStatus != 0) {
                        echo 'CI resource cleanup failed; inspect this build project before the next run.'
                        currentBuild.result = 'FAILURE'
                    }
                }
            }
            junit testResults: 'backend/api/target/surefire-reports/TEST-*.xml,.ci-state/ai-tests.xml', allowEmptyResults: true
            archiveArtifacts artifacts: '.ci-state/*.txt,.ci-state/*.xml,backend/api/target/surefire-reports/TEST-*.xml', allowEmptyArchive: true
            archiveArtifacts artifacts: '.ci-state/migration-policy.json', allowEmptyArchive: true
        }
        cleanup {
            archiveArtifacts artifacts: '.ci-state/admin-*.json,.ci-state/admin-dist.tar.gz', allowEmptyArchive: true
            archiveArtifacts artifacts: '.ci-state/service-manifest.json', allowEmptyArchive: true
            script {
                if (env.GITLAB_STATUS_SHA) {
                    String actualSha = sh(returnStdout: true, script: 'git rev-parse HEAD').trim()
                    if (actualSha != env.GITLAB_STATUS_SHA) {
                        error('Source changed during the build; final status reporting stopped.')
                    }
                    String result = currentBuild.currentResult
                    String state = result == 'SUCCESS' ? 'success' :
                        (result == 'ABORTED' ? 'canceled' : 'failed')
                    echo "GitLab status target: ${env.GITLAB_STATUS_SHA}; result: ${state}"
                    updateGitlabCommitStatus name: env.GITLAB_STATUS_CONTEXT, state: state
                } else {
                    echo 'Checkout was not verified; no GitLab final status was sent.'
                }
            }
        }
    }
}
