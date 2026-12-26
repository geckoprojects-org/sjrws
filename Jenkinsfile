// The publishing pipeline. GitHub Actions (.github/workflows/build.yml) runs every test, including
// the TCKs. Jenkins waits for that run and then only builds and publishes:
//
//   any other branch  build with the unit and OSGi tests
//   snapshot          snapshots to the DIM Nexus and to the snapshot repository of Maven Central
//   main              release to the DIM Nexus and, signed, to the Central Portal. The deployment has
//                     to be released there by hand: https://central.sonatype.com/publishing
//
// Needed on this Jenkins, the same as for org.gecko.messaging:
//   OpenJDK25             JDK tool, Maven comes with ci/mvn.sh
//   dim-nexus             credential, username/password of the DIM Nexus
//   central-portal-token  credential, username/password of a user token of the Central Portal
//   GNUPG_PASSPHRASE      environment of the node, only for releases
//   GNUPGHOME             keyring with the signing key, /var/jenkins_home/.gnupg by default
def publish(String goals) {
    withCredentials([
            usernamePassword(credentialsId: 'dim-nexus', usernameVariable: 'NEXUS_USERNAME', passwordVariable: 'NEXUS_PASSWORD'),
            usernamePassword(credentialsId: 'central-portal-token', usernameVariable: 'CS_USERNAME', passwordVariable: 'CS_PASSWORD')]) {
        // single quotes in the callers: the shell reads the secrets, not Groovy
        sh "ci/mvn.sh \$MAVEN_ARGS_CI ${goals}"
    }
}

pipeline {
    agent any

    tools {
        jdk 'OpenJDK25'
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '5'))
        // Two concurrent runs of a branch would publish the same coordinates twice.
        disableConcurrentBuilds()
        timeout(time: 90, unit: 'MINUTES')
    }

    environment {
        // A repository of this workspace, so concurrent jobs cannot corrupt each other's.
        MAVEN_ARGS_CI = "-B -ntp -s ci/settings.xml -Dmaven.repo.local=${WORKSPACE}/.m2"
    }

    stages {
        // Nothing is built or published from a commit whose tests are not green.
        stage('Wait for GitHub CI') {
            steps {
                sh 'ci/wait-for-github.sh'
            }
        }

        stage('Clean workspace') {
            steps {
                sh 'git clean -ffdx -e .m2'
            }
        }

        stage('Build') {
            when {
                not { anyOf { branch 'snapshot'; branch 'main' } }
            }
            steps {
                sh 'ci/mvn.sh $MAVEN_ARGS_CI verify'
            }
        }

        stage('Publish snapshot') {
            when {
                branch 'snapshot'
            }
            steps {
                script {
                    // -DskipTests: the tests of this commit are green on GitHub
                    publish('deploy -Ppublish -DskipTests')
                    publish('deploy -Ppublish -DskipTests -DaltSnapshotDeploymentRepository=central::https://central.sonatype.com/repository/maven-snapshots/')
                    // needs snapshots of Fennec Codec, everything else is already published if they do not fit
                    catchError(buildResult: 'UNSTABLE', stageResult: 'UNSTABLE') {
                        def codec = 'deploy -Ppublish,codec -DskipTests -pl org.eclipse.osgitech.sjrws.codec -am'
                        publish(codec)
                        publish("${codec} -DaltSnapshotDeploymentRepository=central::https://central.sonatype.com/repository/maven-snapshots/")
                    }
                }
            }
        }

        stage('Publish release') {
            when {
                branch 'main'
            }
            environment {
                MAVEN_GPG_PASSPHRASE = "${env.GNUPG_PASSPHRASE ?: ''}"
                GNUPGHOME = "${env.GNUPGHOME ?: '/var/jenkins_home/.gnupg'}"
            }
            steps {
                script {
                    if (!env.MAVEN_GPG_PASSPHRASE) {
                        error("The signing passphrase is missing: GNUPG_PASSPHRASE in the environment of node '${env.NODE_NAME}'")
                    }
                    // 1.2.3-SNAPSHOT becomes 1.2.3, only in this workspace
                    sh 'ci/mvn.sh $MAVEN_ARGS_CI versions:set -DremoveSnapshot -DprocessAllModules -DgenerateBackupPoms=false'
                    publish('deploy -Ppublish -DskipTests')
                    publish('deploy -Ppublish,central -DskipTests')
                }
            }
        }
    }

    post {
        always {
            junit testResults: '**/target/surefire-reports/TEST-*.xml, **/target/test-reports/**/*.xml', allowEmptyResults: true, skipPublishingChecks: true
        }
    }
}
