<?php

namespace App\Http\Middleware;

use Illuminate\Foundation\Http\Middleware\PreventRequestForgery as Middleware;
use Illuminate\Http\Request;

/**
 * Accepts the CSRF header as the NativePHP Android shell delivers it.
 *
 * The shell remembers the last `_token` field it saw and adds it to every
 * request as X-CSRF-TOKEN, next to the x-csrf-token a page's own fetch() sent.
 * PHP receives the two joined as "token, token", which never equals the session
 * token, so every fetch() without a `_token` field was rejected with a 419.
 */
class PreventRequestForgery extends Middleware
{
    /**
     * Get the CSRF token from the request.
     *
     * @param  Request  $request
     */
    protected function getTokenFromRequest($request): ?string
    {
        $token = parent::getTokenFromRequest($request);

        if (! is_string($token)) {
            return null;
        }

        $sessionToken = (string) $request->session()->token();

        foreach (explode(',', $token) as $candidate) {
            if (hash_equals($sessionToken, trim($candidate))) {
                return trim($candidate);
            }
        }

        return $token;
    }
}
