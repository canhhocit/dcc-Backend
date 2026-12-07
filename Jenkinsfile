pipeline {
    agent any

    options {
        disableConcurrentBuilds()
        buildDiscarder(logRotator(numToKeepStr: '5'))
        timeout(time: 10, unit: 'MINUTES')
    }

    environment {
        MAVEN_OPTS = '-Xms128m -Xmx512m'
        DEPLOY_USER = 'amz'
        DEPLOY_HOST = '118.70.117.152'
        DEPLOY_PORT = '5505'
        REMOTE_DIR  = '/opt/devops-control-center'
        SERVICE_NAME = 'devops-control-center'
        SSH_CRED_ID = 'dcc-server-ssh'
    }

    stages {
        stage('Build JAR') {
            steps {
                sh '''
                    set -e
                    if command -v mvn >/dev/null 2>&1; then
                        mvn -B clean package -DskipTests
                    else
                        CID=$(docker create --memory=768m --cpus=1 \
                            -e MAVEN_OPTS="-Xms128m -Xmx512m" \
                            -v dcc_m2_cache:/root/.m2 \
                            -w /app \
                            maven:3.9-eclipse-temurin-17 \
                            mvn -B clean package -DskipTests)
                        trap 'docker rm -f "$CID" >/dev/null 2>&1 || true' EXIT
                        docker cp "$PWD"/. "$CID":/app
                        docker start -a "$CID"
                        mkdir -p target
                        docker cp "$CID":/app/target/dcc-backend-0.1.0.jar target/dcc-backend-0.1.0.jar
                    fi
                '''
            }
        }

        stage('Deploy to DC (.246)') {
            steps {
                withCredentials([sshUserPrivateKey(
                    credentialsId: "${SSH_CRED_ID}",
                    keyFileVariable: 'SSH_KEY',
                    usernameVariable: 'SSH_USER'
                )]) {
                    sh '''
                        set -e
                        SSH_OPTS="-i ${SSH_KEY} -p ${DEPLOY_PORT} -o StrictHostKeyChecking=accept-new"
                        SCP_OPTS="-i ${SSH_KEY} -P ${DEPLOY_PORT} -o StrictHostKeyChecking=accept-new"

                        scp ${SCP_OPTS} target/dcc-backend-0.1.0.jar ${SSH_USER}@${DEPLOY_HOST}:${REMOTE_DIR}/dcc-backend.jar.new
                        ssh ${SSH_OPTS} ${SSH_USER}@${DEPLOY_HOST} "mv ${REMOTE_DIR}/dcc-backend.jar.new ${REMOTE_DIR}/dcc-backend.jar && sudo systemctl restart ${SERVICE_NAME}"
                        CODE=000
                        for i in $(seq 1 15); do
                            sleep 2
                            CODE=$(ssh ${SSH_OPTS} ${SSH_USER}@${DEPLOY_HOST} "curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8085/api/v1/auth/me || true")
                            echo "Attempt ${i}: Backend health HTTP status: ${CODE}"
                            if [ "${CODE}" = "401" ] || [ "${CODE}" = "200" ]; then
                                exit 0
                            fi
                        done
                        ssh ${SSH_OPTS} ${SSH_USER}@${DEPLOY_HOST} "sudo systemctl status ${SERVICE_NAME} --no-pager -l || true; sudo journalctl -u ${SERVICE_NAME} -n 30 --no-pager || true"
                        exit 1
                    '''
                }
            }
        }
    }

    post {
        always {
            cleanWs()
        }
    }
}
