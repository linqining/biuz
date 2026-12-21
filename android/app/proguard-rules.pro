# 朱批 / Zhupi Android release 混淆规则。
# release 构建已启用 R8（isMinifyEnabled = true）与资源压缩。

# protocol 层使用自研 JsonCodec，无反射字段枚举，默认不需要 keep；若后续引入
# kotlinx.serialization / Gson / Moshi / 反射模型，必须补对应官方规则。

# OkHttp 4.x 官方推荐规则（依赖内也带 consumer rules，这里显式兜底）：
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn org.codehaus.mojo.animal_sniffer.*
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
