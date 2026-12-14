pipeline {
    agent any

    parameters {
        choice(
            name: 'ENVIRONMENT',
            choices: ['dev', 'test'],
            description: 'Выберите окружение для запуска (dev или test)'
        )
        string(
            name: 'DEPLOY_DIR',
            defaultValue: '/projects/lab09_deploy',
            trim: true,
            description: 'Каталог развертывания внутри контейнера Jenkins'
        )
    }

    environment {
        SOURCE_JAR = 'target/lab09-1.0-SNAPSHOT.jar'
        TARGET_ENV = "${params.ENVIRONMENT ?: 'dev'}"
        TARGET_DIR = "${params.DEPLOY_DIR ?: '/projects/lab09_deploy'}"
        MAVEN_OPTS = '-Dstyle.color=never'
    }

    stages {
        stage('Validate Environment') {
            steps {
                sh '''#!/bin/sh -e
                    DIR="${TARGET_DIR%/}"
                    test -n "$DIR" || { echo "ОШИБКА: DEPLOY_DIR пустой"; exit 1; }
                    test -f "config/$TARGET_ENV.properties" || { echo "ОШИБКА: конфиг config/$TARGET_ENV.properties не найден"; exit 1; }
                    echo "Окружение: $TARGET_ENV | Каталог деплоя: $DIR"
                '''
            }
        }

        stage('Build') {
            steps {
                sh 'mvn -B compile'
            }
        }

        stage('Static Analysis') {
            steps {
                sh 'mvn -B checkstyle:check'
            }
        }

        stage('Test') {
            steps {
                sh "mvn -B test -Dtest='!*ReliabilityTest'"
            }
        }

        stage('Reliability Testing') {
            steps {
                echo 'Running reliability tests...'
                sh "mvn -B test -Dtest='*ReliabilityTest'"
            }
        }

        stage('Package') {
            steps {
                sh 'mvn -B clean package -DskipTests'
            }
        }

        stage('Deploy') {
            steps {
                sh '''#!/bin/sh -e
                    DIR="${TARGET_DIR%/}"
                    test -f "$SOURCE_JAR" || { echo "ОШИБКА: JAR не найден: $SOURCE_JAR"; exit 1; }
                    test -f "config/dev.properties" -a -f "config/test.properties" || { echo "ОШИБКА: нет конфигов в config/"; exit 1; }

                    mkdir -p "$DIR/config" "$DIR/backup" "$DIR/logs"

                    if [ -f "$DIR/application.jar" ]; then
                        cp -f "$DIR/application.jar" "$DIR/backup/previous-application.jar"
                        echo "Backup сохранен: $(sha256sum "$DIR/backup/previous-application.jar")"
                    else
                        echo "Предыдущая версия JAR отсутствует (первое развертывание)."
                    fi

                    cp -f "$SOURCE_JAR" "$DIR/application.jar"
                    cp -f config/dev.properties config/test.properties "$DIR/config/"

                    echo "Развернут новый JAR: $(sha256sum "$DIR/application.jar")"
                    ls -la "$DIR" "$DIR/config" "$DIR/backup"
                '''
            }
        }

        stage('Run and Verify') {
            steps {
                withCredentials([string(credentialsId: 'food-delivery-admin-secret', variable: 'ADMIN_PROMO_SECRET')]) {
                    sh '''#!/bin/sh -e
                        DIR="${TARGET_DIR%/}"
                        CONFIG="$DIR/config/$TARGET_ENV.properties"
                        OUT="$DIR/logs/last-smoke-run.out"

                        echo "Запуск $DIR/application.jar (env=$TARGET_ENV)"
                        if ! java -Dapp.config="$CONFIG" \
                                  -Dsmoke.expected.env="$TARGET_ENV" \
                                  -Dapp.log.file="$DIR/logs/application.log" \
                                  -jar "$DIR/application.jar" > "$OUT" 2>&1; then
                            cat "$OUT"
                            echo "ОШИБКА: приложение завершилось с ненулевым кодом"
                            exit 1
                        fi

                        cat "$OUT"
                        grep -q "env=$TARGET_ENV" "$OUT"
                        grep -q "SMOKE TEST PASSED" "$OUT"
                        echo "Smoke-проверка для $TARGET_ENV пройдена."
                    '''
                }
            }
            post {
                failure {
                    sh '''#!/bin/sh -e
                        DIR="${TARGET_DIR%/}"
                        if [ -f "$DIR/backup/previous-application.jar" ]; then
                            cp -f "$DIR/backup/previous-application.jar" "$DIR/application.jar"
                            echo "ROLLBACK выполнен: $(sha256sum "$DIR/application.jar")"
                        else
                            echo "ROLLBACK невозможен: резервная копия отсутствует."
                        fi
                    '''
                }
            }
        }
    }
}
