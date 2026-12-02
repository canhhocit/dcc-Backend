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
                    if command -v mvn >/dev/null 2>&1; then
                        mvn -B clean package -DskipTests
                    else
                        mkdir -p /var/jenkins_home/.m2
                        docker run --rm --memory=768m --cpus=1 \
                            -e MAVEN_OPTS="-Xms128m -Xmx512m" \
                            -v "$PWD":/app \
                            -v /var/jenkins_home/.m2:/root/.m2 \
                            -w /app \
                            maven:3.9-eclipse-temurin-17 \
                            mvn -B clean package -DskipTests
                    fi
                '''
            }
        }

        stage('Deploy to DC (.246)') {
            steps {
                sshagent(credentials: ["${SSH_CRED_ID}"]) {
                    sh '''
                        set -e
                        SSH_OPTS="-p ${DEPLOY_PORT} -o StrictHostKeyChecking=accept-new"
                        SCP_OPTS="-P ${DEPLOY_PORT} -o StrictHostKeyChecking=accept-new"

                        scp ${SCP_OPTS} target/dcc-backend-0.1.0.jar ${DEPLOY_USER}@${DEPLOY_HOST}:${REMOTE_DIR}/dcc-backend.jar.new
                        ssh ${SSH_OPTS} ${DEPLOY_USER}@${DEPLOY_HOST} "
                            mv ${REMOTE_DIR}/dcc-backend.jar.new ${REMOTE_DIR}/dcc-backend.jar &&
                            sudo systemctl restart ${SERVICE_NAME} &&
                            sleep 5 &&
                            curl -fsS http://127.0.0.1:8085/api/v1/auth/me >/dev/null || [ \$? -eq 22 ]
                        "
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
