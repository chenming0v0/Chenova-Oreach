// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

/** 在应用 onCreate 之前保存真实 Context，不加载原生库、不启动解码器。 */
public final class DecoderInitializationProvider extends ContentProvider {
    private static volatile Context application;
    private static DecoderPlatform platform;
    @Override public boolean onCreate() {
        application = getContext().getApplicationContext();
        // Activity 基类包含 Handler，必须由 Provider 所在主线程构造。
        platform = new DecoderPlatform(application);
        return true;
    }
    static DecoderPlatform platform() {
        context();
        return platform;
    }
    static Context context() {
        Context value = application;
        if (value == null) throw new IllegalStateException("Moonlight 解码初始化 Provider 未装配");
        return value;
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        throw new UnsupportedOperationException();
    }
    @Override public String getType(Uri uri) { throw new UnsupportedOperationException(); }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
