# LANSolver

Alpha приложения для вычислительных задач в локальной сети. Сейчас перенесена основа мониторинга из LANmeter: сервер, UI и сборщик метрик; реализовано общее численное ядро интегрирования. Реализованы серверные задачи: создание, разбиение, выдача частей и сбор результатов по HTTP. Java worker и UI задач ещё не реализованы.

LANSolver показывает загрузку CPU, доступную оперативную память и место на дисках компьютеров локальной сети. В браузере доступны текущие ресурсы, история, фильтры, настраиваемые предупреждения, средние значения и выгрузка CSV.

```text
сборщик метрик (Linux / Windows) → HTTP → сервер + H2 → браузер
```

Сборщик написан на Go, сервер — Java 21 / Spring Boot с файловой H2, интерфейс — React / TypeScript / Material UI. Сервер обслуживает UI и API с одного адреса. Приложение рассчитано на доверенную LAN: аутентификации и TLS в нём нет.

## Требования

Для сборки: JDK 21, Node.js 22.13+ ветки 22 либо 24, Corepack и Go 1.27.5. Yarn 4.19.0 выбирается из `web/package.json`, Gradle запускается через wrapper. Версии зависимостей закреплены в манифестах и lock-файлах.
Для запуска готового JAR нужна только Java 21; готовым сборщикам Go не нужен.

Команды ниже выполняются из корня репозитория в Bash, если каталог не указан отдельно. Убедитесь, что `java -version` показывает 21; при необходимости задайте `JAVA_HOME` на установленный JDK 21 и добавьте `$JAVA_HOME/bin` в `PATH`.

## Сборка и обычный запуск

Сначала соберите UI, затем включите его в JAR:

```bash
(cd web && corepack yarn install --immutable && corepack yarn build)
(cd server && ./gradlew --no-daemon build -PincludeWeb=true)
```

Запускайте из `server`, чтобы использовать постоянную БД `server/data/lansolver.mv.db`:

```bash
cd server
java -jar build/libs/lansolver-server.jar
```

Откройте [http://localhost:8080](http://localhost:8080). На другом компьютере используйте `http://<LAN_IP_сервера>:8080`. По умолчанию сервер слушает `0.0.0.0:8080`; `0.0.0.0` не является адресом для браузера или сборщика. IP можно посмотреть через `ip -4 addr` на Linux. Остановка — Ctrl+C.

Если Plugin Portal недоступен из среды сборки, можно повторить Gradle-команду с `--init-script ../tools/gradle-central.init.gradle`: он отдаёт приоритет Maven Central, сохраняя проверку TLS и те же версии.

## Сборщики метрик

Соберите обе версии из корня (результаты в `collector/bin`, в репозиторий не включаются):

```bash
cd collector
export GOFLAGS=-buildvcs=false GOVCS='*:off' GOPROXY=https://proxy.golang.org
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o bin/lansolver-collector-linux-amd64 ./cmd/collector
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -o bin/lansolver-collector-windows-amd64.exe ./cmd/collector
```

Linux, из корня проекта:

```bash
./collector/bin/lansolver-collector-linux-amd64 --server "http://<LAN_IP_сервера>:8080"
```

На Windows скопируйте EXE в отдельную папку, откройте там PowerShell:

```powershell
.\lansolver-collector-windows-amd64.exe --server "http://<LAN_IP_ноутбука>:8080"
```

Сборщик отправляет измерения каждые 10 секунд; `--interval 5s` меняет интервал (допустимо 5–300 секунд). Справка: `--help`. UUID узла сохраняется в пользовательском каталоге конфигурации `LANSolver/node-id` (на Windows обычно `%APPDATA%\LANSolver\node-id`). Для отдельного тестового экземпляра задайте `--state-file <путь>`. Сохраняйте этот файл между запусками; повреждённый UUID не заменяется автоматически.

## Разработка

Два терминала, оба начинают из корня. Сервер:

```bash
cd server
./gradlew --no-daemon bootRun
```

UI:

```bash
cd web
corepack yarn install --immutable
corepack yarn dev
```

Откройте [http://127.0.0.1:5173](http://127.0.0.1:5173). Vite обновляет интерфейс при изменении исходников и проксирует `/api` на `127.0.0.1:8080`. Для этого режима сохраняйте порт сервера 8080 либо согласованно меняйте `web/vite.config.ts`. Каждый процесс останавливается Ctrl+C в своём терминале. Не запускайте JAR и `bootRun` на одном порту одновременно.

## Данные и настройки

H2 сохраняется между перезапусками. Сервер автоматически применяет схему V2 поверх V1, сохраняя телеметрию. Готовые итоги/ошибки задач сохраняются. Автоматическая обработка таймаутов и незавершённых задач после сбоя пока отсутствует: старые сессии отклоняются, занятые назначения автоматически не освобождаются. Подробности — в контракте worker. Относительный путь БД отсчитывается от рабочего каталога **процесса сервера**; запуск из другого каталога с настройкой по умолчанию создаст другую БД. Для явного места хранения задайте абсолютный `LANSOLVER_DB_URL=jdbc:h2:file:/путь/lansolver`. Не копируйте открытую файловую БД; перед резервной копией остановите сервер.

| Переменная | По умолчанию |
| --- | --- |
| `LANSOLVER_BIND_ADDRESS`, `LANSOLVER_PORT` | `0.0.0.0`, `8080` |
| `LANSOLVER_DB_URL` | `jdbc:h2:file:./data/lansolver` |
| `LANSOLVER_DB_USER`, `LANSOLVER_DB_PASSWORD` | `sa`, пустой пароль |
| `LANSOLVER_STALE_AFTER_SECONDS` | `30` (1–31536000) |
| `LANSOLVER_RETENTION_DAYS` | `7` (1–36500) |
| `LANSOLVER_CLEANUP_INTERVAL_MS` | `3600000` (1000–86400000) |

Порог актуальности рекомендуется не меньше трёх интервалов сборщика. Очистка оставляет последний снимок каждого узла даже за пределами срока хранения. Настройки предупреждений браузера сохраняются в localStorage текущего адреса сайта.

Если нет связи, проверьте адрес и порт, работу сервера (`curl http://localhost:8080/api/health`), доступность LAN и firewall. При занятом порту остановите свой предыдущий экземпляр или выберите другой порт и укажите его сборщику. Ошибка Java обычно означает неверную версию JDK; отсутствие UI — сборку JAR без `-PincludeWeb=true` или без предварительного `yarn build`.

- [Архитектура и смысл показателей](docs/architecture.md)
- [Численное ядро: интерфейс, пределы и локальные проверки](docs/numerical-core.md)
- [Контракт задач и worker: сессии, повторы, состояния и ограничения](docs/worker-contract.md)
- [OpenAPI](docs/openapi.yaml) и [примеры JSON/CSV](docs/examples/)
- [Форматирование исходников](tools/STYLE.md)

## Проверки

```bash
(cd web && corepack yarn test && corepack yarn build)
(cd server && ./gradlew --no-daemon test)
(cd collector && GOFLAGS=-buildvcs=false GOVCS='*:off' go test ./... && GOFLAGS=-buildvcs=false GOVCS='*:off' go vet ./...)
python3 -m venv .venv
.venv/bin/pip install -r tools/requirements.txt
.venv/bin/python tools/check_contract.py
```

После сборки JAR с UI и Linux-сборщика короткий локальный сценарий запускает их на свободном loopback-порту, создаёт отдельную БД и UUID, проверяет сохранение истории после перезапуска и останавливает свои процессы:

```bash
python3 tools/smoke_server.py --output /tmp/lansolver-smoke-new
```

Выберите новый пустой каталог для каждого запуска. Запускайте инструмент с Java 21 в PATH либо задайте `--java /путь/к/jdk21/bin/java`. БД и пользовательские данные LANmeter не переносятся; по умолчанию LANSolver использует отдельные БД и каталог UUID.
