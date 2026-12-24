package com.pocketmod.app;

import android.os.ParcelFileDescriptor;

interface IModShellService {
    void destroy() = 16777114;
    String execAsPackage(String packageName, String command) = 1;
    String writeBase64AsPackage(String packageName, String relativePath, String base64Content) = 2;
    String forceStop(String packageName) = 3;
    String installApkStream(in ParcelFileDescriptor apkFd, long fileSize, String installerPackage) = 4;
    String dumpUsageStats() = 5;
    String resetUsageStats(String packageName) = 6;
    String dumpPackageSavesToFd(String packageName, in ParcelFileDescriptor outFd, boolean includeExternal) = 7;
    String readSaveFile(String packageName, String relativePath) = 8;
    String writeSaveFileBase64(String packageName, String relativePath, String base64Content, boolean removeBak) = 9;
    String execShellCommand(String command, String runAsPackage, int timeoutSeconds) = 10;
    void cancelActiveShell() = 11;
    String uninstallPackage(String packageName, boolean keepData) = 12;
}
