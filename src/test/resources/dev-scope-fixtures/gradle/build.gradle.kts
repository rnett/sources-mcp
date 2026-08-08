plugins {
    java
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.google.guava:guava:33.0.0-jre")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testCompileOnly("org.jetbrains.kotlin:kotlin-test")
    developmentOnly("org.springframework.boot:spring-boot-devtools:3.3.0")
    testFixtures("com.example:my-fixtures:1.0")
}
