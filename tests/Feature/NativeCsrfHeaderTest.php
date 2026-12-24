<?php

use Illuminate\Support\Facades\Http;

beforeEach(function () {
    // Laravel skips CSRF checks in the "testing" environment.
    $this->app->detectEnvironment(fn () => 'production');

    Http::fake(['*/chat/messages' => Http::response(['data' => ['id' => 7, 'body' => 'Hej']], 201)]);

    $this->withSession(['_token' => 'current-token', 'api_token' => 'tok-123']);
});

it('sends a chat message when the Android shell duplicates the CSRF header', function (string $header) {
    $this->post('/api/chat/messages', ['body' => 'Hej'], ['X-CSRF-TOKEN' => $header])
        ->assertCreated()
        ->assertJson(['id' => 7]);
})->with([
    'single header' => 'current-token',
    'same token twice' => 'current-token, current-token',
    'stale token first' => 'token-from-before-login, current-token',
    'stale token last' => 'current-token, token-from-before-login',
]);

it('still rejects requests without the session token', function (array $headers) {
    $this->post('/api/chat/messages', ['body' => 'Hej'], $headers)->assertStatus(419);

    Http::assertNothingSent();
})->with([
    'no header' => [[]],
    'wrong token' => [['X-CSRF-TOKEN' => 'wrong']],
    'two wrong tokens' => [['X-CSRF-TOKEN' => 'wrong, also-wrong']],
    'empty values' => [['X-CSRF-TOKEN' => ', ']],
]);
