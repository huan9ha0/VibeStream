package com.vibestream.notification.service;

record NotificationChange(long userId, long seq, boolean opened, String message) {}
