package com.wareejiye.system.ussd

import kotlinx.coroutines.sync.Mutex

/** One USSD session at a time: two flows on screen together steal each other's popups and mix up the answers. */
object UssdSession {
    val lock = Mutex()
}
