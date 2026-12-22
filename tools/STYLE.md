# Стиль исходников

Java — google-java-format **1.35.0**, режим `--aosp` (4 пробела). TypeScript/TSX и web-конфигурации — Prettier **3.8.1**, настройки в корневом `.prettierrc.json`. Python — Black **26.12.0**. Go — `gofmt` из Go **1.27.5**. Kotlin DSL и SQL оформляются вручную с 4 пробелами: объявления, поля и операторы на отдельных строках. Общие настройки редактора — `.editorconfig`.

Из корня проекта, с установленными инструментами указанных версий:

```bash
java -jar /путь/google-java-format-1.35.0-all-deps.jar --aosp --replace $(find server/src -name '*.java')
npx --yes prettier@3.8.1 --write 'web/src/**/*.{ts,tsx}' web/vite.config.ts web/index.html 'web/*.json' .prettierrc.json server/src/main/resources/application.yaml
black tools/*.py
find collector -name '*.go' -exec gofmt -w {} +
```

JAR форматтера доступен в [Maven Central](https://repo.maven.apache.org/maven2/com/google/googlejavaformat/google-java-format/1.35.0/google-java-format-1.35.0-all-deps.jar). Black устанавливается в отдельное виртуальное окружение через `python -m pip install black==26.12.0`; форматтеры не нужны для сборки приложения.

Комментарии редкие и по-русски: объясняют неочевидное решение, а не пересказывают оператор. Машинные директивы, лицензии и сторонние уведомления сохраняются. Зависимости, wrapper, lock-файлы, бинарники, примеры протокола и сохранённые результаты проверок не форматируются.
