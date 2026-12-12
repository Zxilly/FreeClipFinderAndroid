# Android 发布签名

签名从 0.0.1 开始沿用。证书 SHA-256 为 `12815363d6823b144bfe0d654597f992fe09930443ea1340f6e5b08729fdaa39`。

仓库只保存经 GnuPG AES-256 加密的 `signing/release.p12.gpg`。内层为有口令的 PKCS#12，别名为 `freeclipfinder`。加密文件和密钥库使用同一高熵口令，在 GitHub 中由 Actions 仓库 Secret `ANDROID_KEYSTORE_PASSWORD` 提供。

## GitHub Actions

更新签名文件或签名工作流并推送到 master 时，[Release signing](../.github/workflows/signing.yml) 会解密文件，核对签名证书指纹。推送版本标签 `v*` 或在 master 上手动执行工作流时，还会构建、签名并验证发布包。下载名为 `FreeClip-Finder-signed` 的构建产物即可获得 APK 和 SHA-256 文件。发布 GitHub Release 仍是单独一步。

## 本地

`.signing/` 只用于本地，已由 Git 忽略。现有签名机用 `.signing/release.p12` 和 `.signing/release.password`。在新机器上通过独立的安全渠道恢复口令，口令文件仅一行，使用无 BOM 的 UTF-8。可用以下命令还原密钥库并签名。请限制目录访问权限，切勿提交口令文件或明文密钥库。

```sh
umask 077
gpg --batch --pinentry-mode loopback --no-symkey-cache --passphrase-file .signing/release.password \
  --output .signing/release.p12 --decrypt signing/release.p12.gpg
bash ./gradlew "-Dorg.gradle.java.home=$JAVA_HOME" :app:assembleRelease
apksigner sign --ks .signing/release.p12 --ks-key-alias freeclipfinder \
  --ks-pass file:.signing/release.password --out FreeClip-Finder.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk
apksigner verify --verbose --print-certs FreeClip-Finder.apk
```

发布前核对签名指纹。GitHub Secret 无法下载，请另外保管离线备份。
