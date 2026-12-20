# 1. Setup

[All steps](README.md) · [Switch languages](index.html)

Call `configureService` once, from `Application` or the first screen, before `enqueueDownload`. That call writes `DownloadConfig` to disk. The foreground service reads it on the next start. Listeners are not written to disk; register them again each process.

## Step 1. Add the library

**Kotlin**

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.mirajabi:MobileDownloadManeger:v1.4.1")
}
```

**Java**

```groovy
repositories {
    maven { url 'https://jitpack.io' }
}

dependencies {
    implementation 'com.github.mirajabi:MobileDownloadManeger:v1.4.1'
}
```

## Step 2. Configure the service once

The library manifest merges the service, both receivers, and the `FileProvider` (`${applicationId}.downloader.provider`). A host that targets API 34 or higher still needs `FOREGROUND_SERVICE_DATA_SYNC` in its own manifest if the merger does not already satisfy the target. The library declares it.

**Kotlin**

```kotlin
DownloadForegroundService.configureService(this) {
    chunkCount(4)
}
```

**Java**

```java
DownloadForegroundService.configureService(this, builder -> {
    builder.chunkCount(4);
    return kotlin.Unit.INSTANCE;
});
```

## DNS fallback

DNS fallback is optional. Add dns(...) inside your existing configureService block or MobileDownloadManager.create(context) builder. Import com.miaadrajabi.downloader.DownloadDnsConfig. Replace the example hostname and IP with your own. For automatic backup only, use emptyList<String>() in Kotlin or java.util.Collections.<String>emptyList() in Java.

```kotlin
DownloadForegroundService.configureService(this) {
    chunkCount(4)
    dns(DownloadDnsConfig(
        hosts = mapOf("downloads.example.com" to listOf("192.0.2.10")),
        maxAttempts = 3,
        retryDelayMillis = 500L,
        backupMaxAgeMillis = 86_400_000L
    ))
}
```

```java
DownloadForegroundService.configureService(this, builder -> {
    builder.chunkCount(4);
    builder.dns(new DownloadDnsConfig(
        java.util.Collections.singletonMap("downloads.example.com",
            java.util.Collections.singletonList("192.0.2.10")),
        3, 500L, 86_400_000L));
    return kotlin.Unit.INSTANCE;
});
```

Only exact lowercase hostnames listed in hosts use this policy. Keep the original HTTPS URL, including any signed query. DNS fallback leaves the hostname and TLS checks intact.

maxAttempts counts the first lookup (1–10, default 3). The delay between attempts is 0–10,000 ms (default 500). Android may cache failures. A successful lookup stops retries. HTTP errors and TLS failures do not trigger DNS fallback.

After all lookups fail, OkHttp gets the latest unexpired direct HTTPS address first, then the configured numeric IPs in order, without duplicates. With neither available, lookup throws UnknownHostException. A first offline lookup needs a configured address and a usable network route.

The backup survives process restarts. Its default lifetime is 24 hours from the last successful direct HTTPS connection acquisition. Set backupMaxAgeMillis to 0 to ignore backups. Storage is per hostname across networks. Service settings persist for scheduled downloads.

To test, complete a direct HTTPS connection, restart the app and simulate DNS failure while keeping the server reachable. Repeat with backupMaxAgeMillis set to 0 to exercise the configured IPs.

## Step 3. Fill every optional setting

Defaults are in the comment on the right. Java has no default arguments on these methods, so pass every parameter. `periodicSchedule` and `exactSchedule` clear each other. Pick one. The block below uses a weekday schedule and leaves the periodic call commented.

`notificationIcon` is stored with the config and used for the download notification. `setNotificationIcon` is the icon for the short startup notification that runs before the saved config is applied. Set both to the same drawable.

`addListener` on the builder belongs to a `MobileDownloadManager` you keep yourself. `configureService` does not keep that object. Callbacks from the foreground service come from `registerListener`.

**Kotlin**

```kotlin
val listener = object : DownloadListener {
    override fun onCompleted(handle: DownloadHandle) {
        Log.i("MDM", "completed ${handle.id}")
    }
    override fun onFailed(handle: DownloadHandle, error: Throwable?) {
        Log.e("MDM", "failed ${handle.id}", error)
    }
}

val downloadDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
    ?: filesDir

DownloadForegroundService.setNotificationIcon(R.drawable.ic_stat_download)
DownloadForegroundService.configureService(this) {
    chunkCount(4)                         // default 3, minimum 1
    chunkParallel(true)                   // default true
    chunkMinSize(256 * 1024L)             // default 512 KB, minimum 64 KB

    retryPolicy(
        maxAttempts = 5,                  // default 3
        initialDelayMillis = 3_000L,     // default 2_000
        backoffMultiplier = 1.5f          // default 2
    )

    enforceForeground(true)               // default true

    notificationChannel(
        id = "tms_downloads",             // default "mobile_downloader"
        name = "TMS downloads",           // default "Mobile Downloader"
        description = "Package downloads" // default "Background downloads"
    )
    notificationIcon(R.drawable.ic_stat_download) // default null, then the system download icon
    notificationShowProgress(true)        // default true
    notificationPersistent(true)          // default true

    exactSchedule(
        hour = 2,
        minute = 15,
        weekday = Weekday.TUESDAY,        // null means every day
        allowWhileIdle = true             // default true
    )
    // periodicSchedule(60)               // alternative; minimum applied interval is 15
    schedulerUseAlarmManager(false)       // default false, WorkManager

    storageDestinations(listOf(DownloadDestination.Custom(downloadDir.absolutePath)))
    storageOverwrite(true)                // default true
    storageValidateFreeSpace(
        validate = true,                  // default true
        minBytes = 32L * 1024 * 1024      // default 10 MB
    )
    storageUsePublicDownloads(false)      // default false

    installerPromptOnCompletion(
        enabled = false,                  // default false
        fallbackMimeType = "application/vnd.android.package-archive"
    )

    integrityValidation(
        verifyFileSize = true,            // default true
        verifyChecksum = true,            // default true, runs only when a checksum is set
        verifyApkStructure = true,        // default true, only .apk and .apks
        verifyContentType = false,        // default false
        verifyApkSignature = false        // default false
    )

}

DownloadForegroundService.registerListener(listener)
```

**Java**

```java
DownloadListener listener = new DownloadListener() {
    @Override public void onQueued(DownloadHandle handle) { }
    @Override public void onStarted(DownloadHandle handle) { }
    @Override public void onProgress(DownloadHandle handle, DownloadProgress progress) { }
    @Override public void onPaused(DownloadHandle handle) { }
    @Override public void onResumed(DownloadHandle handle) { }
    @Override public void onCompleted(DownloadHandle handle) {
        Log.i("MDM", "completed " + handle.getId());
    }
    @Override public void onFailed(DownloadHandle handle, Throwable error) {
        Log.e("MDM", "failed " + handle.getId(), error);
    }
    @Override public void onRetry(DownloadHandle handle, int attempt) { }
    @Override public void onCancelled(DownloadHandle handle) { }
};

File downloadDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
if (downloadDir == null) {
    downloadDir = getFilesDir();
}

DownloadForegroundService.setNotificationIcon(R.drawable.ic_stat_download);
File finalDownloadDir = downloadDir;
DownloadForegroundService.configureService(this, builder -> {
    builder.chunkCount(4);
    builder.chunkParallel(true);
    builder.chunkMinSize(256 * 1024L);
    builder.retryPolicy(5, 3_000L, 1.5f);
    builder.enforceForeground(true);
    builder.notificationChannel("tms_downloads", "TMS downloads", "Package downloads");
    builder.notificationIcon(R.drawable.ic_stat_download);
    builder.notificationShowProgress(true);
    builder.notificationPersistent(true);
    builder.exactSchedule(2, 15, Weekday.TUESDAY, true);
    builder.schedulerUseAlarmManager(false);
    builder.storageDestinations(Collections.singletonList(
            new DownloadDestination.Custom(finalDownloadDir.getAbsolutePath())
    ));
    builder.storageOverwrite(true);
    builder.storageValidateFreeSpace(true, 32L * 1024 * 1024);
    builder.storageUsePublicDownloads(false);
    builder.installerPromptOnCompletion(false, "application/vnd.android.package-archive");
    builder.integrityValidation(true, true, true, false, false);
    return kotlin.Unit.INSTANCE;
});
DownloadForegroundService.registerListener(listener);
```

## Step 4. This section, filled in

Step 3 is the filled configuration. Nothing else on this page is required. A host that skips `configureService` still downloads: the service loads defaults and logs that the saved file was missing.

Next: [where the file is written](02-storage.md).
