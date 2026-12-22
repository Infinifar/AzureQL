# AzureQL v2.4.3

## 中文

客户端版本 **AzureQL 2.4.3** · versionCode **32** · 服务端适配目标 **青龙 2.24.0**

- **ML-DSA-65 客户端证书**可通过登录页或账户设置导入。支持由 ML-DSA-65 CA 签发的客户端证书，服务端需支持 TLS 1.3 和 `mldsa65` 客户端签名。
- 每个账户使用一份包含客户端证书、配对私钥和所需证书链的 `.p12` 或 `.pfx`。ML-DSA 模式会拒绝包含多个客户端身份的文件。部分 PKCS#12 加密方式不支持空密码，建议设置非空密码。私有 CA 选项用于验证面板 HTTPS 证书。
- 登录页先加载证书，再保存密码。密码错误时可直接修改，已保存的密码不回填到输入框。选择历史账户会同步切换证书和私有 CA，更换证书文件后需重新输入密码。
- 已配置 ML-DSA 的账户仍可在明确授权后访问 HTTP 地址。明文连接不使用 mTLS。
- RSA 和 EC 客户端证书继续使用系统 TLS。新增密码错误、缺少私钥、证书与密钥不匹配及不支持的 ML-DSA 参数提示。

## English

Client **AzureQL 2.4.3** · versionCode **32** · Target server **QingLong 2.24.0**

- Import **ML-DSA-65 client identities** on the login or account settings screen. The client CA can also use ML-DSA-65. The server must support TLS 1.3 and `mldsa65` client signatures.
- Export one identity per account with its private key and certificate chain in a password-protected `.p12` or `.pfx` file. ML-DSA mode rejects files with multiple client identities. Some PKCS#12 encryption formats require a nonempty password. Use the private CA option to verify the panel’s HTTPS certificate.
- The sign-in screen loads the certificate before saving the password. You can correct an invalid password in place. Selecting a saved account also switches its certificate and private CA. Enter the password again after replacing a certificate file.
- Accounts configured with ML-DSA can still use an HTTP address with explicit consent. Cleartext HTTP offers no mutual TLS.
- RSA and EC identities continue to use platform TLS. Error messages distinguish incorrect passwords, missing or mismatched keys, and unsupported ML-DSA parameter sets.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.4.2...v2.4.3) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.4.3/THIRD_PARTY_NOTICES.md)
