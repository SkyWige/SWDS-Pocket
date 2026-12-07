# Сборка SWDS Pocket 1.13

## Сборка через GitHub Actions без секретов

В репозитории уже хранится `app/ci-fallback.jks`. Если `SIGNING_KEYSTORE_B64` и `SIGNING_PASSWORD` не заданы, `app/build.gradle.kts` автоматически использует этот ключ. Дополнительные secrets и переменная `SWDS_ALLOW_TEST_KEY` не нужны.

После замены `app/build.gradle.kts` на версию из этого обновления достаточно закоммитить и отправить изменения в репозиторий. Workflow `.github/workflows/build.yml` соберёт APK и загрузит его как artifact; для `main` также будет создан GitHub Release.

## Важное ограничение подписи

`ci-fallback.jks` хранится в репозитории и предназначен для сборок без приватных secrets. APK с ним можно установить как отдельную/тестовую установку. Обновить уже установленный Pocket без удаления приложения получится только в том случае, если установленная версия подписана тем же сертификатом `ci-fallback.jks`. Если ранее использовался другой приватный ключ, Android отклонит обновление из-за несовпадения подписи.

Не публикуйте приватный production-keystore и не используйте публичный fallback-ключ для распространения конфиденциальных production-сборок.

## Локальная сборка

Требуются JDK 17 и Android SDK 35. Укажите `ANDROID_HOME` или `ANDROID_SDK_ROOT`, затем выполните:

- Windows: `build-apk.bat`
- Linux/macOS: `./build-apk.sh`

Если `app/release.jks` и `SIGNING_PASSWORD` заданы, будет использован приватный ключ. Иначе будет использован `app/ci-fallback.jks`.

APK: `app/build/outputs/apk/release/app-release.apk`.
