package app.pixelshade;

import android.app.Activity;
import android.os.Bundle;

/**
 * Opens the shade. Point a launcher gesture (for example Lawnchair's swipe down) at this
 * activity to get the Pixel behaviour of pulling the shade down from anywhere on home.
 */
public class OpenShadeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ShadeService s = ShadeService.instance;
        if (s != null && s.shade != null) {
            s.shade.openFully("qs".equals(getIntent().getStringExtra("mode")));
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
