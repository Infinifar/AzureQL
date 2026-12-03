package com.autopanel.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val azureQlProfileRule = Regex("^[HSP]*Lcom/autopanel/.*")

@LargeTest
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startup() {
        prepareFreshInstallForBenchmark()
        baselineProfileRule.collect(
            packageName = TARGET_PACKAGE,
            includeInStartupProfile = true,
            filterPredicate = azureQlProfileRule::matches
        ) {
            AzureQlJourneys(this).apply {
                startAndWait()
                awaitStartupDestination()
            }
        }
    }

    @Test
    fun primaryTabNavigation() {
        collectSignedInJourney { switchPrimaryTabs(openDependenciesFromSettings = false) }
    }

    @Test
    fun scrollScriptDirectory() {
        val directoryPath = BenchmarkArguments.optional("azureql.benchmark.scriptDirectory")
        assumeTrue("Script scrolling requires the azureql.benchmark.scriptDirectory fixture", directoryPath != null)
        val directory = requireNotNull(directoryPath)
        collectSignedInJourney {
            openBottomTab("脚本", "Scripts")
            positionScriptDirectory(directory)
            clickVisibleScriptDirectory(directory)
            scrollForward(repetitions = 4)
        }
    }

    private fun collectSignedInJourney(journey: AzureQlJourneys.() -> Unit) {
        val preflight = AzureQlJourneys.forFixtureReadiness()
        preflight.startAndWait()
        assumeTrue("Sign in to AzureQL on the test device to collect this journey", preflight.awaitStartupDestination())

        prepareFreshInstallForBenchmark()
        baselineProfileRule.collect(
            packageName = TARGET_PACKAGE,
            includeInStartupProfile = false,
            filterPredicate = azureQlProfileRule::matches
        ) {
            AzureQlJourneys(this).apply {
                startAndWait()
                check(awaitStartupDestination()) { "AzureQL lost its saved test account between startup and collection" }
                journey()
            }
        }
    }
}
