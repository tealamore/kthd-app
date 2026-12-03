package com.tealamore.kthd

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.findNavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import android.view.Menu
import android.view.MenuItem
import androidx.lifecycle.lifecycleScope
import com.tealamore.kthd.bandit.ResilientBandit
import com.tealamore.kthd.bandit.RewardWindowRecovery
import com.tealamore.kthd.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.tealamore.kthd.network.ApiClient
import com.tealamore.kthd.network.RequestSyncManager

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ApiClient.init(applicationContext)
        RequestSyncManager.startSync(applicationContext)
        recoverAndSyncBandits()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        setSupportActionBar(binding.toolbar)

        val navHostFragment =
            supportFragmentManager.findFragmentById(R.id.nav_host_fragment_content_main) as NavHostFragment
        val navController = navHostFragment.navController

        appBarConfiguration = AppBarConfiguration(navController.graph)
        setupActionBarWithNavController(navController, appBarConfiguration)

        navController.addOnDestinationChangedListener { _, destination, _ ->
            if (!ConsentManager.hasConsented(this) && destination.id != R.id.ConsentFragment) {
                navController.navigate(R.id.ConsentFragment)
                return@addOnDestinationChangedListener
            }
            if (destination.id == R.id.ConsentFragment) {
                supportActionBar?.setDisplayHomeAsUpEnabled(false)
            }
            invalidateOptionsMenu()
        }
    }

    /**
     * On app start: finish reward windows interrupted by a force quit or restart, then sync the
     * bandits, so offline work is uploaded as soon as the participant opens the app (after a
     * force stop, Android holds back background jobs until then).
     */
    private fun recoverAndSyncBandits() {
        if (!ConsentManager.hasConsented(this)) return
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                RewardWindowRecovery.create(appContext).recover()
            } finally {
                ResilientBandit.get(appContext).requestSync()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // Inflate the menu; this adds items to the action bar if it is present.
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val settingsItem = menu.findItem(R.id.action_settings)
        settingsItem?.isVisible = ConsentManager.hasConsented(this)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        return when (item.itemId) {
            R.id.action_settings -> {
                if (!ConsentManager.hasConsented(this)) {
                    return true
                }
                val navHostFragment =
                    supportFragmentManager.findFragmentById(R.id.nav_host_fragment_content_main) as NavHostFragment
                val navController = navHostFragment.navController
                if (navController.currentDestination?.id != R.id.SettingsFragment) {
                    navController.navigate(R.id.SettingsFragment)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = findNavController(R.id.nav_host_fragment_content_main)
        return navController.navigateUp(appBarConfiguration)
                || super.onSupportNavigateUp()
    }
}