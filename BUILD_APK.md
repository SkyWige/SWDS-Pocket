# Сборка SWDS Pocket 1.13

## Требования
- Windows 10/11 или Linux/macOS
- JDK 17
- Android SDK с Android 35
- Исходный приватный keystore, которым подписана установленная версия Pocket

## Важно о подписи
Чтобы установить APK поверх существующего SWDS Pocket без удаления приложения и потери локальных данных, нужна **та же подпись**, что у установленной версии. Не используйте `app/ci-fallback.jks` для production-обновления.

Храните keystore и пароль только у себя. Не отправляйте их в чат и не добавляйте в архив проекта.

По умолчанию Gradle ожидает:
- `app/release.jks`
- `SIGNING_PASSWORD`
- alias `swds`

Если параметры отличаются, задайте:
- `SWDS_KEYSTORE_PATH` — путь к keystore;
- `SWDS_KEY_ALIAS` — alias ключа;
- `SWDS_KEY_PASSWORD` — пароль ключа (если отличается от пароля хранилища).

## Windows 10/11
1. Установите JDK 17 и Android SDK 35.
2. Добавьте `ANDROID_HOME` или `ANDROID_SDK_ROOT` в переменные среды.
3. Скопируйте исходный keystore в `app/release.jks` (или задайте `SWDS_KEYSTORE_PATH`).
4. Задайте `SIGNING_PASSWORD` в переменных среды.
5. Запустите `build-apk.bat`.
6. APK появится в `app\\build\\outputs\\apk\\release\\app-release.apk`.

Пример временного задания пароля в текущем окне `cmd`:
```bat
set SIGNING_PASSWORD=ВАШ_ПАРОЛЬ
set SWDS_KEY_ALIAS=swds
build-apk.bat
```

## Linux / macOS
```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export SIGNING_PASSWORD='ВАШ_ПАРОЛЬ'
export SWDS_KEY_ALIAS='swds'
./build-apk.sh
```

## Версия
`version.properties` задаёт версию `1.13`; код сборки по умолчанию `47`. При необходимости задайте `SWDS_VERSION_CODE` больше текущего `versionCode`.

## Тестовая сборка
Публичный fallback-ключ разрешается только явным флагом `SWDS_ALLOW_TEST_KEY=true`. Такой APK предназначен для тестовой установки и может не обновить уже установленное приложение. Не распространяйте его как production-сборку.
