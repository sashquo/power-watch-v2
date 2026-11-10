package com.example.powerwatchviewer
import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate

class ComparisonCacheTest {
    @Test fun previousPeriodRestoresPrivateCacheWithoutNetworkAndClearsOnScopeChange()=runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation();val c=instrumentation.targetContext
        val settings=c.getSharedPreferences("screen",0);val old=settings.getString("device",null)
        val store=ViewModelStore();var model: ViewerModel?=null
        try {
            val repo=localFixture(c,System.currentTimeMillis()+3600000,System.currentTimeMillis()+7200000)
            settings.edit().putString("device","TEST").commit()
            val end=LocalDate.parse(today()).minusDays(7);val start=end.minusDays(6)
            val route="/v1/analytics?from=$start&to=$end&device_id=TEST"
            repo.save(route,JSONObject().put("days",JSONArray()).put("TEST_marker",70))
            instrumentation.runOnMainSync {model=ViewModelProvider(store,ViewModelProvider.AndroidViewModelFactory(c.applicationContext as Application))[ViewerModel::class.java]}
            withTimeout(5000){while(model!!.state.value.deviceId!="TEST")delay(20)}
            instrumentation.runOnMainSync {model!!.refreshComparison()}
            withTimeout(5000){while(model!!.state.value.previousAnalytics==null)delay(20)}
            assertEquals(70,model!!.state.value.previousAnalytics!!.getInt("TEST_marker"))
            instrumentation.runOnMainSync {model!!.selectDevice("OTHER")}
            assertNull(model!!.state.value.previousAnalytics)
        } finally {
            instrumentation.runOnMainSync {store.clear()};settings.edit().putString("device",old).commit();clearLocalFixture(c)
        }
    }
}
