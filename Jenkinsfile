// The publishing pipeline. GitHub Actions (.github/workflows/build.yml) runs every test, including
// the TCKs. Jenkins waits for that run, builds without the OSGi tests and publishes:
//
//   any other branch  build with the unit tests
//   snapshot          snapshots to the DIM Nexus (dim-snapshot) and to the snapshot repository of Maven Central
//   main              release to the DIM Nexus (dim-release) and, signed, into dist/bundles, which
//                     .github/scripts/sonatype-upload.sh hands to the Central Portal as one deployment.
//                     It has to be published there by hand: https://central.sonatype.com/publishing
//
// The mechanics are in cnf/ext/release.bnd and in the bnd library of Fennec. DO_RELEASE decides the
// version of the bundles, so build and release are one call of Gradle.
//
// Needed on this Jenkins, the same as for org.gecko.messaging, from which this file is taken:
//   OpenJDK25             JDK tool; Gradle comes with the wrapper
//   dim-nexus             credential, username/password of the DIM Nexus
//   central-portal-token  credential, username/password of a user token of the Central Portal
//   GNUPG_PASSPHRASE      environment of the node, or the credential gnupg-passphrase (secret text)
//   GNUPGHOME             keyring with the signing key, /var/jenkins_home/.gnupg by default, or the
//                         credential gnupg-private-key (secret file), imported for one run
// GPG_PASSPHRASE is what makes bnd add the repository of Maven Central and sign. Both targets are
// the point of the stage, so anything missing fails the run with its name.
def publish() {
    def has = { binding ->
        try {
            withCredentials([binding]) { }
            return true
        } catch (e) {
            return false
        }
    }
    def nexus = usernamePassword(credentialsId: 'dim-nexus', usernameVariable: 'NEXUS_USERNAME', passwordVariable: 'NEXUS_PASSWORD')
    def portal = usernamePassword(credentialsId: 'central-portal-token', usernameVariable: 'CS_USERNAME', passwordVariable: 'CS_PASSWORD')
    def passphrase = string(credentialsId: 'gnupg-passphrase', variable: 'GPG_PASSPHRASE')
    def key = file(credentialsId: 'gnupg-private-key', variable: 'GNUPG_KEY_FILE')
    def problems = []
    def creds = []
    if (has(nexus)) creds << nexus else problems << "Jenkins credential 'dim-nexus' (username/password, the Nexus login)"
    if (has(portal)) creds << portal else problems << "Jenkins credential 'central-portal-token' (username/password, the Portal user token)"
    def passphraseFrom
    if (env.GNUPG_PASSPHRASE) {
        passphraseFrom = 'GNUPG_PASSPHRASE of the Jenkins environment'
    } else if (has(passphrase)) {
        creds << passphrase
        passphraseFrom = "Jenkins credential 'gnupg-passphrase'"
    } else {
        problems << "the signing passphrase: neither GNUPG_PASSPHRASE in the environment of node '${env.NODE_NAME}' nor a Jenkins credential 'gnupg-passphrase' (secret text)"
    }
    def importKey = has(key)
    if (importKey) creds << key
    if (problems) {
        error("Cannot publish to the Nexus and Maven Central - missing: ${problems.join('; ')}")
    }
    echo "publish on node '${env.NODE_NAME}': passphrase from ${passphraseFrom}, keyring ${importKey ? 'imported for this run' : env.GNUPGHOME}, credentials ${creds.size()}"
    def body = {
        // The key must be in the keyring, whichever one it is.
        def keys = sh(returnStdout: true, script: 'gpg --batch --list-secret-keys --with-colons 2>/dev/null | grep -c "^sec" || true').trim()
        if (keys == '0' || keys == '') {
            error("No secret key in the keyring ${env.GNUPGHOME} on node '${env.NODE_NAME}' - the signing key has to be there, or come as the Jenkins credential 'gnupg-private-key' (secret file, ASCII export).")
        }
        // What bnd will release to: both names, or the run is pointless. A snapshot goes to the
        // Portal's snapshot repository and the Nexus, a release to the Nexus and dist/bundles,
        // which the upload below hands to the Portal.
        def release = env.DO_RELEASE == 'true'
        def expected = release ? (env.NEXUS_RELEASE == 'false' ? ['Dist'] : ['Release', 'Dist']) : ['Sonatype', 'Release']
        def repos = sh(returnStdout: true, script: './gradlew -q :org.gecko.sjrws.common:bndproperties $COMMON_ARGS 2>/dev/null | grep "^-releaserepo:" || true').trim()
        echo "bnd ${repos}"
        if (!expected.every { repos.contains(it) }) {
            error("bnd would release to '${repos}' - expected ${expected.join(' and ')}. DO_RELEASE or GPG_PASSPHRASE did not reach bnd, or maven-central is off (cnf/ext/release.bnd, the fennec library's releng/central.bnd).")
        }
        sh 'rm -rf dist'
        sh './gradlew clean build release -x testOSGi $COMMON_ARGS'
        // The codec module needs snapshots of Fennec Codec. Everything else is published if they do not fit.
        catchError(buildResult: 'UNSTABLE', stageResult: 'UNSTABLE') {
            sh './gradlew :org.gecko.sjrws.codec:release -x testOSGi $COMMON_ARGS -Pcodec'
        }
        if (release) {
            centralUpload()
        }
    }
    withCredentials(creds) {
        if (importKey) {
            withEnv(["GNUPGHOME=${env.WORKSPACE}/.gnupg-run"]) {
                try {
                    sh 'rm -rf "$GNUPGHOME" && mkdir -p "$GNUPGHOME" && chmod 700 "$GNUPGHOME" && gpg --batch --quiet --import "$GNUPG_KEY_FILE"'
                    body()
                } finally {
                    sh 'rm -rf "$GNUPGHOME"'
                }
            }
        } else {
            body()
        }
    }
}

// The Maven Central half of a release, the way bnd releases itself (bnd docs, 'Sonatype Central
// Portal Publishing'): bnd has written the signed release into dist/bundles; the scripts bnd
// ships upload that directory as one deployment and follow it until the Portal has validated it.
// SONATYPE_PUBLISHING_TYPE USER_MANAGED (the default) leaves the validated deployment waiting
// for 'Publish' at central.sonatype.com/publishing; AUTOMATIC publishes it right away.
def centralUpload() {
    def jars = sh(returnStdout: true, script: 'find dist/bundles -name "*.jar" | wc -l').trim()
    def signed = sh(returnStdout: true, script: 'find dist/bundles -name "*.jar.asc" | wc -l').trim()
    echo "dist/bundles: ${jars} jars, ${signed} signatures"
    if (jars == '0' || jars != signed) {
        error("dist/bundles holds ${jars} jars and ${signed} signatures - the Portal would reject the deployment. Nothing was uploaded to Maven Central.")
    }
    // The Portal's bearer token is base64(username:password) of the user token.
    sh '''#!/bin/bash
        set -euo pipefail
        export SONATYPE_BEARER=$(printf '%s:%s' "$CS_USERNAME" "$CS_PASSWORD" | base64 -w0)
        .github/scripts/sonatype-upload.sh --publishing-type "${SONATYPE_PUBLISHING_TYPE:-USER_MANAGED}" \
            --name "${JOB_BASE_NAME} #${BUILD_NUMBER} $(git rev-parse --short HEAD)" dist/bundles
        # 0: validated or published, 2: still in progress, anything else: failed.
        for i in $(seq 1 90); do
            sleep 10
            rc=0
            .github/scripts/sonatype-status.sh dist/bundles || rc=$?
            [ "$rc" -eq 2 ] || exit "$rc"
            sleep 10
        done
        echo "The Portal did not finish validating within 30 minutes; see central.sonatype.com/publishing" >&2
        exit 1
    '''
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
        JAVA_OPTS = "-Xms2048m -Xmx2048m -XX:MaxMetaspaceSize=1024m ${sh(script:'echo $JAVA_OPTS', returnStdout: true).trim()}"
        // A workspace-local artifact cache, so concurrent jobs cannot corrupt each other's.
        COMMON_ARGS = "--no-daemon --stacktrace -Dmaven.repo.local=${WORKSPACE}/.m2-bnd"
    }

    stages {
        // Jenkins starts on the same push as GitHub Actions, but first waits for that run and
        // stops if it is not green, so nothing is built or published from an untested commit.
        stage('Wait for GitHub CI') {
            steps {
                script {
                    int result = sh(script: 'ci/wait-for-github.sh', returnStatus: true)
                    if (result == 3) {
                        // not red: nothing is wrong with the commit, a newer one has taken its place
                        currentBuild.result = 'NOT_BUILT'
                    }
                    if (result != 0) {
                        error 'Nothing is published, see the message above'
                    }
                }
            }
        }

        stage('Clean workspace') {
            steps {
                // Projects removed from git leave their ignored bin/ and generated/ folders
                // behind, and the bnd workspace plugin takes every root folder for a project.
                // .m2 was the repository of the Maven build and is removed here: bnd must not read what Maven left
                sh 'git clean -ffdx -e .m2-bnd'
            }
        }

        // Bundles and unit tests; the OSGi tests and the TCKs are left to GitHub Actions.
        stage('Build') {
            when {
                not { anyOf { branch 'snapshot'; branch 'main' } }
            }
            steps {
                echo "Building ${env.BRANCH_NAME}"
                sh './gradlew clean build -x testOSGi $COMMON_ARGS'
            }
        }

        stage('Publish snapshot') {
            when {
                branch 'snapshot'
            }
            environment {
                // ${tstamp}-SNAPSHOT on every bundle, x.y.z-SNAPSHOT in Maven, which sends the
                // Release repository to dim-snapshot and the Sonatype repository to the Portal's
                // snapshot repository.
                DO_RELEASE = 'false'
                GPG_PASSPHRASE = "${env.GNUPG_PASSPHRASE ?: ''}"
                GNUPGHOME = "${env.GNUPGHOME ?: '/var/jenkins_home/.gnupg'}"
            }
            steps {
                echo "Publishing a snapshot of ${env.BRANCH_NAME} to the DIM Nexus and the Maven Central snapshots"
                script { publish() }
            }
        }

        stage('Publish release') {
            when {
                branch 'main'
            }
            environment {
                // Bare versions, which send the Release repository to dim-release; cnf/ext/release.bnd
                // adds Dist (dist/bundles) for the Central upload.
                DO_RELEASE = 'true'
                GPG_PASSPHRASE = "${env.GNUPG_PASSPHRASE ?: ''}"
                GNUPGHOME = "${env.GNUPGHOME ?: '/var/jenkins_home/.gnupg'}"
            }
            steps {
                echo "Releasing ${env.BRANCH_NAME} to the DIM Nexus and Maven Central"
                script { publish() }
            }
        }
    }

    post {
        always {
            junit testResults: '**/generated/test-reports/**/TEST-*.xml', allowEmptyResults: true, skipPublishingChecks: true
        }
    }
}
