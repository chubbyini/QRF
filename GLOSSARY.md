# QRF

QRF is an offline-only personal mission control for incoming messages and phone calls that preserves deleted messages, prioritizes what matters, and gates who can ring the phone.

## Notifications & Triage

**Source Account**:
A distinct messaging app instance or profile on the phone, such as Main WhatsApp, Dual WhatsApp, WhatsApp Business, or Slack.
_Avoid_: App, account, package

**Conversation**:
A saved message thread belonging to one Source Account.
_Avoid_: Chat, room, channel

**Message**:
A single captured notification entry within a Conversation, preserved permanently until retention expires.
_Avoid_: Notification, alert, item

**Deleted Message**:
A Message whose sender later retracted or deleted it, flagged with its deletion time while keeping its original text.
_Avoid_: Removed notification, erased message

**Lane**:
A priority bucket (`Urgent`, `Work`, or `Noise`) that determines how a Conversation or Message is organized and alerted.
_Avoid_: Folder, category, tag

**Triage Rule**:
A user-defined matcher on Source Account, sender or thread title, or message keyword that routes Messages and Conversations into a Lane.
_Avoid_: Filter, automation

**VIP Alert**:
A high-priority alert that cuts through muted Focus Modes when a VIP person or Urgent rule triggers.
_Avoid_: Override, alarm

**Focus Mode**:
A toggleable state controlling which Lanes are allowed to interrupt the user while silent capture continues.
_Avoid_: Do Not Disturb, quiet hours

**Daily SITREP**:
A once-daily summary of unread counts by Lane, Deleted Messages caught, and Screened Calls.
_Avoid_: Digest, report

## Calls

**Call Mode**:
The active screening policy: Allow-list only, Block-list, or Silence-all.
_Avoid_: Filter mode, screening profile

**Screened Call**:
An incoming cellular call evaluated by QRF and recorded with its caller, time, and decision.
_Avoid_: Blocked call, missed call

**Repeat-Caller Breakthrough**:
An emergency override that lets a non-blocked caller ring through after calling 5 times within a configured window (default 15 minutes).
_Avoid_: Bypass, emergency ring

**Auto-SMS**:
An automatic text reply sent when a call is silenced or rejected, subject to cooldown and exclusions.
_Avoid_: Auto-reply, canned text

**WhatsApp Call Screening**:
Screening incoming WhatsApp voice and video calls across Main WhatsApp, Dual WhatsApp, and WhatsApp Business using either Silence mode (canceling the incoming ring) or Decline mode (rejecting the call), subject to the active Call Mode and Repeat-Caller Breakthrough.
_Avoid_: VoIP blocker, call hook

## Access & Privacy

**Edge Panel**:
A swipe-out drawer from the screen edge for quick access to priority threads.
_Avoid_: Overlay, sidebar

**App Lock**:
The fingerprint or PIN gate that guards QRF screens, blanks the Edge Panel, and restricts the home-screen widget to the Sojourner mark.
_Avoid_: Encryption, vault lock
