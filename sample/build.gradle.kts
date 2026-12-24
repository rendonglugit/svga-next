plugins { id("com.android.application"); kotlin("android") }
android {
    namespace = "dev.svganext.sample"
    compileSdk = 35
    defaultConfig { applicationId = "dev.svganext.sample"; minSdk = 21; targetSdk = 35; versionCode = 6; versionName = rootProject.version.toString(); testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildTypes {
        create("benchmark") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}
kotlin { jvmToolchain(17) }
configurations.all {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.github.yyued:SVGAPlayer-Android"))
            .using(project(":svga-compat"))
            .because("Simulate zero-code drop-in replacement of official svgaplayer in demo")
    }
}

dependencies {
    implementation(project(":svga-runtime"))
    // 模拟存量项目：声明依赖官方库坐标！通过上方的 dependencySubstitution 自动被替换为 :svga-compat
    implementation("com.github.yyued:SVGAPlayer-Android:2.6.1")
    implementation(project(":benchmark-upstream"))
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
