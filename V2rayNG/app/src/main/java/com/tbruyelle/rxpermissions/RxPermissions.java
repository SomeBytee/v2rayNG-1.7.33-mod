package com.tbruyelle.rxpermissions;

import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import java.util.HashMap;
import java.util.Map;

import rx.Observable;
import rx.subjects.PublishSubject;

/**
 * Minimal in-repo replacement for the former
 * com.tbruyelle.rxpermissions:rxpermissions:0.9.4 artifact, which
 * was only published to the shut-down JCenter repository (and
 * later re-uploads to Maven Central were flagged for malicious
 * lint payloads, so they are not used). Only the API this app
 * uses is provided: constructor(Activity) and
 * request(String...) -> Observable<Boolean> (true = all granted).
 * A retained headless fragment performs the actual request, the
 * same approach the original library used.
 */
public class RxPermissions {

    private static final String TAG = "RxPermissionsFragment";

    private final RxPermissionsFragment fragment;

    public RxPermissions(Activity activity) {
        FragmentManager fm = activity.getFragmentManager();
        Fragment existing = fm.findFragmentByTag(TAG);
        if (existing instanceof RxPermissionsFragment) {
            fragment = (RxPermissionsFragment) existing;
        } else {
            fragment = new RxPermissionsFragment();
            fm.beginTransaction().add(fragment, TAG).commitAllowingStateLoss();
            fm.executePendingTransactions();
        }
    }

    public Observable<Boolean> request(final String... permissions) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || fragment.allGranted(permissions)) {
            return Observable.just(true);
        }
        return fragment.requestPermissions(permissions);
    }

    public static class RxPermissionsFragment extends Fragment {

        private final Map<Integer, PublishSubject<Boolean>> subjects = new HashMap<>();
        private int nextRequestCode = 0x4d00;

        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            setRetainInstance(true);
        }

        boolean allGranted(String[] permissions) {
            Activity activity = getActivity();
            if (activity == null) {
                return false;
            }
            for (String permission : permissions) {
                if (activity.checkSelfPermission(permission)
                        != PackageManager.PERMISSION_GRANTED) {
                    return false;
                }
            }
            return true;
        }

        synchronized Observable<Boolean> requestPermissions(String[] permissions) {
            PublishSubject<Boolean> subject = PublishSubject.create();
            int requestCode = nextRequestCode++;
            subjects.put(requestCode, subject);
            requestPermissions(permissions, requestCode);
            return subject;
        }

        @Override
        public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                               int[] grantResults) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
            PublishSubject<Boolean> subject;
            synchronized (this) {
                subject = subjects.remove(requestCode);
            }
            if (subject == null) {
                return;
            }
            boolean granted = grantResults.length > 0;
            for (int result : grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) {
                    granted = false;
                    break;
                }
            }
            subject.onNext(granted);
            subject.onCompleted();
        }
    }
}
