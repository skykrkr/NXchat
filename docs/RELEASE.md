# 发布版构建与校验

GitHub Releases 上的安装包由项目维护者的发布密钥签名。任何人都可以按下面的步骤从源码构建发布版：应用内容与公开安装包一致，但自行签名得到的 APK 签名不同。

## 发布签名构建

发布签名只在同时提供以下环境变量时启用；密钥与口令不写入仓库，也不要提交 `local.properties` 或任何密钥文件。

| 环境变量 | 说明 |
|---|---|
| `NXCHAT_KEYSTORE_PATH` | 密钥库文件路径（PKCS12 或 JKS） |
| `NXCHAT_KEYSTORE_PASSWORD` | 密钥库口令 |
| `NXCHAT_KEY_ALIAS` | 密钥别名，默认 `nxchat` |
| `NXCHAT_KEY_PASSWORD` | 密钥口令，默认与密钥库口令相同 |

在环境中设置这些变量后再执行发布构建：

```bash
./gradlew assembleRelease
```

Windows：

```powershell
.\gradlew.bat assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`（已签名）。

未提供这些环境变量时，`assembleRelease` 仍可执行，但只生成未签名的 `app-release-unsigned.apk`，不能直接安装。调试构建 `assembleDebug` 使用 Android SDK 自带的调试密钥，与发布签名无关。

## 自行生成密钥库（可选）

如果只是自行构建安装，也可以在本地生成自己的密钥库：

```bash
keytool -genkeypair -keystore release.p12 -storetype PKCS12 -alias nxchat \
  -keyalg RSA -keysize 2048 -validity 10000
```

按提示设置口令与证书信息，然后按上表设置环境变量并执行发布构建。请妥善保管密钥库与口令；更换密钥后，新包不能覆盖安装旧版本。

## 校验安装包

校验文件摘要：

```bash
sha256sum NXchat-0.1.0.apk
```

PowerShell：

```powershell
Get-FileHash .\NXchat-0.1.0.apk -Algorithm SHA256
```

核对签名与证书（`apksigner` 位于 Android SDK 的 `build-tools` 目录）：

```bash
apksigner verify --verbose --print-certs NXchat-0.1.0.apk
```

确认输出中的签名方案校验通过，并将证书 SHA-256 指纹与 Release 说明中公布的值对照。
