package com.beacon.home;

import android.service.notification.NotificationListenerService;

/**
 * Only here so Android lets beacon see which app is playing music (Now playing on Home). It doesn't read,
 * keep or react to notifications.
 */
public class MediaListener extends NotificationListenerService {}
