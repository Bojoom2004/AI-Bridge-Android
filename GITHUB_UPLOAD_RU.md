# Загрузка AI Bridge на GitHub с Android-телефона

## Самый простой способ — Termux + Git

Веб-интерфейс GitHub на телефоне обычно не умеет загружать целые деревья папок. Не загружайте файлы по одному: передайте проект через Git из Termux.

1. Установите Termux из F-Droid: https://f-droid.org/packages/com.termux/ (не используйте устаревшую сборку из Google Play).
2. Создайте на GitHub пустой репозиторий `AI-Bridge-Android`. Не добавляйте README, License или .gitignore при создании.
3. Скачайте ZIP проекта на телефон и поместите его в `Download`.
4. В Termux выполните:

```sh
pkg update -y
pkg install git unzip -y
termux-setup-storage
cd ~/storage/downloads
unzip AI-Bridge-Android-0.2.0-source.zip
cd AI-Bridge-Android
git init
git add .
git commit -m "AI Bridge 0.2.0"
git branch -M main
git remote add origin https://github.com/ВАШ_ЛОГИН/AI-Bridge-Android.git
git push -u origin main
```

Замените `ВАШ_ЛОГИН` на свой логин GitHub. При запросе пароля GitHub используйте Personal Access Token (PAT), а не пароль от аккаунта. Создайте токен с доступом к этому репозиторию (для fine-grained token — Contents: Read and write). Не отправляйте токен никому и не вставляйте его в файлы проекта.

После `git push` GitHub автоматически запустит сборку. Откройте репозиторий → Actions → последний запуск → Artifacts → `AI-Bridge-debug-apk`.

## Что важно

- Архив содержит одну корневую папку `AI-Bridge-Android`, а внутри — все исходные подпапки и файлы. Структура Android-проекта сохранена: объединять исходники в один каталог нельзя, Gradle ожидает эти пути.
- В `.github/workflows/build.yml` уже настроена автоматическая сборка APK при push в `main` и ручной запуск через Actions → Build AI Bridge APK → Run workflow.
- Если GitHub запросит авторизацию, используйте HTTPS Personal Access Token. Никогда не публикуйте его в чате или репозитории.
