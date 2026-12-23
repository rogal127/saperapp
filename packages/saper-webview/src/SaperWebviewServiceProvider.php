<?php

namespace Saper\SaperWebview;

use Illuminate\Support\ServiceProvider;

/**
 * The plugin has no PHP API: all of its work happens in the Android shell.
 * NativePHP identifies plugins by their service provider, so it must exist.
 */
class SaperWebviewServiceProvider extends ServiceProvider {}
