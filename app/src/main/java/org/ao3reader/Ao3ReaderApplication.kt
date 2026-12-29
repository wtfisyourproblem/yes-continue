package org.ao3reader

import android.app.Application

class Ao3ReaderApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
