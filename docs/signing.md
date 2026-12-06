# 固定安装包签名

从 versionCode 36（11.2.cn.06-war3.1）起，本地 Debug、Release 与 GitHub Actions
统一使用已有的 `war3-release.jks` / `war3` 证书。证书 SHA-256 为：

```text
285722a503c811f94414292f433d0e76f0d57f87392b7a2a5288c899bff4d31d
```

公开指纹记录在 `gradle/war3-signing-sha256.txt`。打包前验证私钥、密码及指纹；
缺失时构建失败，不生成新证书，不回退到默认调试签名，也不输出未签名安装包。
禁止通过 `android.injected.signing.*` 绕过固定证书。

## 本地构建

保留 `keystore/war3-release.jks`，在被 Git 忽略的 `keystore/signing.properties`
配置 `WAR3_STORE_PASS` 与 `WAR3_KEY_PASS`。也可通过环境变量或 Gradle 属性提供。
不要将私钥或密码提交到仓库。安全备份现有密钥及密码，后续换电脑仍使用它们。

```powershell
./gradlew.bat :app:verifyWar3Signing
./gradlew.bat :app:testDebugUnitTest :app:assembleRelease
```

本机 NDK 版本不同时，可追加 `"-PndkVersion=26.3.11579264"`。

## GitHub Actions

仓库 Actions Secrets 配置：

- `WAR3_KEYSTORE_BASE64`：同一份现有密钥文件的 Base64。
- `WAR3_STORE_PASS`：密钥库密码。
- `WAR3_KEY_PASS`：`war3` 私钥密码。

`.ci/restore-signing.sh` 在临时构建环境中恢复密钥。
默认工作流保留 assets 并编译原生运行库，运行单测、生成完整 Release APK，
再用 apksigner 校验证书指纹。产物 `War3-full-signed` 保留 30 天。
手动原生检查工作流不含 assets，仅用于编译检查。
CNB 构建同样需要以上三个环境变量。

旧版本若使用不同证书，不能直接覆盖；固定签名不会改变旧 APK 的身份。
已经使用上述正式证书安装的版本可继续覆盖升级。
