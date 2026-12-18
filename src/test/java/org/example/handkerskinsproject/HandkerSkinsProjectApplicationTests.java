package org.example.handkerskinsproject;

import org.example.handkerskinsproject.fetcher.MarketWsManager;
import org.example.handkerskinsproject.scheduler.PriceMonitoringScheduler;
import org.example.handkerskinsproject.service.BalanceCacheService;
import org.example.handkerskinsproject.service.MinPriceCacheService;
import org.example.handkerskinsproject.service.NameDictionaryService;
import org.example.handkerskinsproject.service.TopOrderCacheService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
        "telegrambots.enabled=false",
        "telegram.bot.token=123456789:TEST_TOKEN",
        "market-csgo.api.key=test-key",
        "market-csgo.buy.dry-run=true"
})
@MockitoBean(types = {
        MarketWsManager.class,
        PriceMonitoringScheduler.class,
        BalanceCacheService.class,
        MinPriceCacheService.class,
        NameDictionaryService.class,
        TopOrderCacheService.class
})
class HandkerSkinsProjectApplicationTests {

    @Test
    void contextLoads() {
    }
}