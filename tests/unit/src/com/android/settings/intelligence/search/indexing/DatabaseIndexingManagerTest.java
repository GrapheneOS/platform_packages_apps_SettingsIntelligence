/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.settings.intelligence.search.indexing;

import static com.android.settings.intelligence.search.indexing.IndexDatabaseHelper.IndexColumns.DATA_KEY_REF;
import static com.android.settings.intelligence.search.indexing.IndexDatabaseHelper.IndexColumns.ENABLED;
import static com.android.settings.intelligence.search.indexing.IndexDatabaseHelper.Tables.TABLE_PREFS_INDEX;
import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.provider.SearchIndexablesContract;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.settings.intelligence.search.SearchIndexableRaw;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(AndroidJUnit4.class)
public class DatabaseIndexingManagerTest {

    private static final String TEST_AUTHORITY = "com.example.test.settings";
    private static final String TEST_KEY = "test_pref_key";

    private Context mContext;
    private List<ResolveInfo> mProviders;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        mProviders = mContext.getPackageManager().queryIntentContentProviders(
                new Intent(SearchIndexablesContract.PROVIDER_INTERFACE), 0);
        resetIndexState();
    }

    @After
    public void tearDown() {
        resetIndexState();
    }

    @Test
    public void performIndexing_incremental_unblocksQueriesBeforeCollectingProviders() {
        IndexDatabaseHelper.setIndexed(mContext, mProviders);

        AtomicBoolean isFullIndexSeen = new AtomicBoolean(true);
        AtomicBoolean completeDuringCollect = new AtomicBoolean(false);
        AtomicBoolean readyBeforeCollect = new AtomicBoolean(false);
        AtomicInteger readyCallbacks = new AtomicInteger(0);

        DatabaseIndexingManager manager = new DatabaseIndexingManager(mContext) {
            @Override
            PreIndexData getIndexDataFromProviders(
                    List<ResolveInfo> providers, boolean isFullIndex) {
                isFullIndexSeen.set(isFullIndex);
                completeDuringCollect.set(isIndexingComplete());
                readyBeforeCollect.set(readyCallbacks.get() == 1);
                return new PreIndexData();
            }
        };
        manager.mIsIndexingComplete.set(false);

        boolean shouldNotifyAfter = manager.performIndexing(readyCallbacks::incrementAndGet);

        assertThat(isFullIndexSeen.get()).isFalse();
        assertThat(completeDuringCollect.get()).isTrue();
        assertThat(readyBeforeCollect.get()).isTrue();
        assertThat(readyCallbacks.get()).isEqualTo(1);
        assertThat(shouldNotifyAfter).isFalse();
    }

    @Test
    public void performIndexing_fullIndex_blocksQueriesUntilFinished() {
        AtomicBoolean isFullIndexSeen = new AtomicBoolean(false);
        AtomicBoolean completeDuringCollect = new AtomicBoolean(true);
        AtomicInteger readyCallbacks = new AtomicInteger(0);

        DatabaseIndexingManager manager = new DatabaseIndexingManager(mContext) {
            @Override
            PreIndexData getIndexDataFromProviders(
                    List<ResolveInfo> providers, boolean isFullIndex) {
                isFullIndexSeen.set(isFullIndex);
                completeDuringCollect.set(isIndexingComplete());
                return new PreIndexData();
            }
        };
        manager.mIsIndexingComplete.set(true);

        boolean shouldNotifyAfter = manager.performIndexing(readyCallbacks::incrementAndGet);

        assertThat(isFullIndexSeen.get()).isTrue();
        assertThat(completeDuringCollect.get()).isFalse();
        assertThat(readyCallbacks.get()).isEqualTo(0);
        assertThat(shouldNotifyAfter).isTrue();
    }

    @Test
    public void performIndexing_incrementalWithChangedNonIndexableKey_requestsRequeryAfterUpdate() {
        DatabaseIndexingManager setupManager = new DatabaseIndexingManager(mContext);
        PreIndexData initialData = new PreIndexData();
        SearchIndexableRaw raw = new SearchIndexableRaw(mContext);
        raw.title = "Test Setting";
        raw.screenTitle = "Test Screen";
        raw.packageName = mContext.getPackageName();
        raw.className = "com.example.TestFragment";
        raw.key = TEST_KEY;
        initialData.addDataToUpdate(TEST_AUTHORITY, Collections.singletonList(raw));
        setupManager.updateDatabase(initialData, true /* isFullIndex */);
        IndexDatabaseHelper.setIndexed(mContext, mProviders);

        AtomicInteger readyCallbacks = new AtomicInteger(0);
        DatabaseIndexingManager manager = new DatabaseIndexingManager(mContext) {
            @Override
            PreIndexData getIndexDataFromProviders(
                    List<ResolveInfo> providers, boolean isFullIndex) {
                PreIndexData incrementalData = new PreIndexData();
                incrementalData.addNonIndexableKeysForAuthority(
                        TEST_AUTHORITY, Collections.singleton(TEST_KEY));
                return incrementalData;
            }
        };

        boolean shouldNotifyAfter = manager.performIndexing(readyCallbacks::incrementAndGet);

        assertThat(readyCallbacks.get()).isEqualTo(1);
        assertThat(shouldNotifyAfter).isTrue();
        assertThat(getEnabledState(TEST_KEY)).isEqualTo(0);
    }

    private int getEnabledState(String key) {
        SQLiteDatabase db = IndexDatabaseHelper.getInstance(mContext).getReadableDatabase();
        try (Cursor cursor = db.query(
                TABLE_PREFS_INDEX,
                new String[]{ENABLED},
                DATA_KEY_REF + " = ?",
                new String[]{key},
                null,
                null,
                null)) {
            assertThat(cursor.moveToFirst()).isTrue();
            return cursor.getInt(0);
        }
    }

    private void resetIndexState() {
        IndexDatabaseHelper helper = IndexDatabaseHelper.getInstance(mContext);
        helper.reconstruct(helper.getWritableDatabase());
    }
}
