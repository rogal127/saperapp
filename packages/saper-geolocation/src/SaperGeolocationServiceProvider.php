<?php

namespace Saper\SaperGeolocation;

use Illuminate\Support\ServiceProvider;

/**
 * The plugin has no PHP API: all of its work happens in the Android shell.
 * NativePHP identifies plugins by their service provider, so it must exist.
 */
class SaperGeolocationServiceProvider extends ServiceProvider {}
