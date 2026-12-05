package com.wordway.android

import android.app.Activity
import android.os.Bundle
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.createAndroidWordwayCore

class MainActivity : Activity() {
    private var viewModel: WordwayViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Minimal shell verifying linkage against KMP :shared WordwayCore + WordwayViewModel.
        val core = createAndroidWordwayCore(applicationContext)
        viewModel = WordwayViewModel(core)
    }

    override fun onDestroy() {
        viewModel?.close()
        viewModel = null
        super.onDestroy()
    }
}
