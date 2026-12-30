// FinFlow pipeline for Jenkins. Jenkins does the CI half; Argo CD does the CD half.
//
//   every branch:   build + test, check the Helm charts, build the five Docker images
//   main only:      publish the images to the registry, write the new image version into the Git
//                   repository (helm/values/tags), then wait for Argo CD to deploy it and check it is healthy
//
// Jenkins never touches the cluster to deploy. Argo CD sees the new commit in Git and deploys it.
// Walkthrough: docs/cicd.md

def SERVICES = ['account-service', 'transfer-service', 'ledger-service', 'fraud-detection-service', 'notification-service']

pipeline {
    agent any

    options {
        timestamps()
        timeout(time: 120, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '15', artifactNumToKeepStr: '5'))
        disableConcurrentBuilds()
    }

    parameters {
        string(name: 'IMAGE_REPO_PREFIX', defaultValue: 'localhost:5001',
               description: 'Registry the images are published to. The local one needs no login.')
        booleanParam(name: 'SKIP_TESTS', defaultValue: false,
                     description: 'Compile and package only. Quicker, but nothing is tested.')
        booleanParam(name: 'RUN_E2E', defaultValue: false,
                     description: 'After deployment, run the full end-to-end test against the cluster (main only).')
    }

    environment {
        DOCKER_BUILDKIT = '1'
        // Where Argo CD reads the deployment files: the same GitHub repository Jenkins reads the code from.
        GITOPS_REPO_URL = 'https://github.com/guruscott-meyer/finflow.git'
    }

    stages {
        stage('Prepare') {
            steps {
                script {
                    env.SHORT_SHA = sh(script: 'git rev-parse --short=7 HEAD', returnStdout: true).trim()
                    def message = sh(script: 'git log -1 --pretty=%B', returnStdout: true).trim()
                    def branch = env.BRANCH_NAME ?: (env.GIT_BRANCH ?: '').replaceFirst('^origin/', '')

                    // The pipeline commits the new image versions itself. Those commits must not start another build.
                    env.BOT_COMMIT = message.contains('[skip ci]') ? 'true' : 'false'
                    env.IS_RELEASE = (branch == 'main' && !env.CHANGE_ID) ? 'true' : 'false'

                    currentBuild.displayName = "#${env.BUILD_NUMBER} ${branch} ${env.SHORT_SHA}"
                    if (env.BOT_COMMIT == 'true') {
                        currentBuild.description = 'Skipped: a deployment commit made by the pipeline'
                        currentBuild.result = 'NOT_BUILT'
                    }
                }
            }
        }

        stage('Run') {
            when { expression { env.BOT_COMMIT != 'true' } }
            stages {

                stage('Verify') {
                    parallel {
                        stage('Build and test') {
                            steps {
                                script {
                                    def skip = params.SKIP_TESTS ? '-DskipTests' : ''
                                    sh "mvn -B -ntp ${skip} clean verify"
                                }
                            }
                            post {
                                always {
                                    junit allowEmptyResults: true, testResults: '**/target/surefire-reports/*.xml'
                                }
                            }
                        }

                        stage('Check the Helm charts') {
                            steps {
                                sh '''#!/bin/bash
set -euo pipefail
services="account-service transfer-service ledger-service fraud-detection-service notification-service"
check() { kubeconform -strict -summary -ignore-missing-schemas; }

helm lint helm/finflow-dev-infra
helm template finflow-infra helm/finflow-dev-infra | check
helm lint helm/finflow-observability
helm template finflow-observability helm/finflow-observability | check

for svc in $services; do
  echo "== $svc"
  helm lint helm/finflow-service -f helm/values/common.yaml -f "helm/values/$svc.yaml" -f "helm/values/tags/$svc.yaml"
  helm template "$svc" helm/finflow-service -f helm/values/common.yaml -f "helm/values/$svc.yaml" -f "helm/values/tags/$svc.yaml" | check
  # Again with the AWS example switched on, so the ingress, autoscaler and disruption budget are checked too.
  helm template "$svc" helm/finflow-service -f helm/values/common.yaml -f "helm/values/$svc.yaml" \\
    -f "helm/values/tags/$svc.yaml" -f helm/values/aws-example.yaml | check
done
'''
                            }
                        }
                    }
                }

                // One at a time: building them together can run Docker out of memory.
                stage('Build images') {
                    steps {
                        script {
                            for (svc in SERVICES) {
                                sh "docker build --build-arg SERVICE=${svc} -t ${params.IMAGE_REPO_PREFIX}/finflow/${svc}:sha-${env.SHORT_SHA} ."
                            }
                        }
                    }
                }

                stage('Publish images') {
                    when { expression { env.IS_RELEASE == 'true' } }
                    steps {
                        script {
                            for (svc in SERVICES) {
                                sh "docker push ${params.IMAGE_REPO_PREFIX}/finflow/${svc}:sha-${env.SHORT_SHA}"
                            }
                        }
                    }
                }

                // This is the hand-over to Argo CD: write the new image version into Git and push it.
                stage('Update deployment files') {
                    when { expression { env.IS_RELEASE == 'true' } }
                    steps {
                        withCredentials([usernamePassword(credentialsId: 'github-credentials',
                                                          usernameVariable: 'GIT_USER', passwordVariable: 'GIT_PASS')]) {
                            sh '''#!/bin/bash
set -euo pipefail
for svc in account-service transfer-service ledger-service fraud-detection-service notification-service; do
  printf '# Written by the Jenkins pipeline. Do not edit by hand.\\nimage:\\n  repository: %s/finflow/%s\\n  tag: sha-%s\\n' \\
    "$IMAGE_REPO_PREFIX" "$svc" "$SHORT_SHA" > "helm/values/tags/$svc.yaml"
done

git config user.name "jenkins"
git config user.email "jenkins@finflow.local"
git add helm/values/tags
if git diff --cached --quiet; then
  echo "The deployment files are already up to date."
else
  git commit -m "ci: deploy sha-${SHORT_SHA} [skip ci]"
fi

url="https://${GIT_USER}:${GIT_PASS}@github.com/guruscott-meyer/finflow.git"
git pull --rebase "$url" main
git push "$url" HEAD:main
'''
                        }
                        script {
                            env.NEW_SHA = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
                        }
                    }
                }

                // Argo CD does the deploying. Here we only ask it to look right away, and wait for it to finish.
                stage('Verify deployment (Argo CD)') {
                    when { expression { env.IS_RELEASE == 'true' } }
                    steps {
                        script {
                            def reachable = sh(script: 'kubectl cluster-info > /dev/null 2>&1', returnStatus: true) == 0
                            def argoReady = reachable && sh(script: 'kubectl -n argocd get application finflow-infra > /dev/null 2>&1', returnStatus: true) == 0
                            if (!reachable) {
                                unstable('Jenkins cannot reach the cluster, so the deployment was NOT verified. Argo CD still deploys it; check the Argo CD screen.')
                            } else if (!argoReady) {
                                unstable('Argo CD is not installed yet (or has no FinFlow applications), so there was nothing to verify. Run scripts/argocd-install.ps1; it deploys what this build published.')
                            } else {
                                sh '''#!/bin/bash
set -euo pipefail
apps="finflow-infra account-service transfer-service ledger-service fraud-detection-service notification-service"

# Ask each application to look at Git now instead of waiting for its next check.
for app in $apps; do
  kubectl -n argocd annotate application "$app" argocd.argoproj.io/refresh=hard --overwrite > /dev/null
done

deadline=$((SECONDS + 1200))
for app in $apps; do
  while true; do
    rev=$(kubectl -n argocd get application "$app" -o jsonpath='{.status.sync.revision}')
    sync=$(kubectl -n argocd get application "$app" -o jsonpath='{.status.sync.status}')
    health=$(kubectl -n argocd get application "$app" -o jsonpath='{.status.health.status}')
    echo "$app: commit=${rev:0:7} sync=$sync health=$health"
    if [ "$rev" = "$NEW_SHA" ] && [ "$sync" = "Synced" ] && [ "$health" = "Healthy" ]; then
      break
    fi
    if [ "$SECONDS" -gt "$deadline" ]; then
      echo "Timed out waiting for $app. Look at it on the Argo CD screen."
      exit 1
    fi
    sleep 10
  done
done
echo "Everything is deployed and healthy."
'''
                            }
                        }
                    }
                }

                stage('End-to-end test') {
                    when { expression { env.IS_RELEASE == 'true' && params.RUN_E2E } }
                    steps {
                        sh '''#!/bin/bash
set -euo pipefail
# Make the services in the cluster reachable on localhost inside this container, then run the same script you run by hand.
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true' EXIT
for pair in keycloak:8080 account-service:8081 transfer-service:8082 ledger-service:8083 fraud-detection-service:8084 notification-service:8085 jaeger:16686; do
  name=${pair%%:*}
  port=${pair##*:}
  kubectl -n finflow port-forward "svc/$name" "$port:$port" > /dev/null 2>&1 &
  pids+=($!)
done
sleep 10
pwsh -NoProfile -File scripts/e2e.ps1 -WaitSeconds 300
'''
                    }
                }
            }
        }
    }

    post {
        always {
            cleanWs(deleteDirs: true, notFailBuild: true)
        }
    }
}
