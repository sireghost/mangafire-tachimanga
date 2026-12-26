package suwayomi.tachidesk.manga.impl.util.lang

import rx.Observable

suspend fun <T> Observable<T>.awaitSingle(): T = toBlocking().single()
