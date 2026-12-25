<?php
declare(strict_types=1);
/**
 * Collecteur OBD Bridge — reçoit un relevé JSON du téléphone.
 * Écrit dans <home>/obd-data/obd-YYYY-MM-DD.jsonl et <home>/obd-data/last.json
 */
header('Content-Type: application/json; charset=utf-8');

$home = realpath(__DIR__ . '/../../..');
if ($home === false) { $home = dirname(__DIR__, 3); }
$dir  = $home . '/obd-data';

// jeton hors racine web
$tokenFile = $dir . '/.token';
$token = is_readable($tokenFile) ? trim((string) file_get_contents($tokenFile)) : '';
if ($token === '') {
    http_response_code(500);
    echo json_encode(['ok' => false, 'error' => 'jeton absent', 'attendu_chemin' => $tokenFile, 'home' => $home]);
    exit;
}
$hdr = $_SERVER['HTTP_X_OBD_TOKEN'] ?? ($_GET['token'] ?? '');
if (!hash_equals($token, $hdr)) {
    http_response_code(403);
    echo json_encode(['ok' => false, 'error' => 'jeton invalide']);
    exit;
}

$raw = file_get_contents('php://input');
if ($raw === false || $raw === '') {
    http_response_code(422);
    echo json_encode(['ok' => false, 'error' => 'corps vide']);
    exit;
}
if (strlen($raw) > 400000) {
    http_response_code(413);
    echo json_encode(['ok' => false, 'error' => 'corps trop volumineux', 'bytes' => strlen($raw)]);
    exit;
}

$data = json_decode($raw, true);
if (!is_array($data)) {
    http_response_code(422);
    echo json_encode(['ok' => false, 'error' => 'JSON invalide',
                      'recu' => substr(preg_replace('/\s+/', ' ', $raw), 0, 140)]);
    exit;
}

if (!is_dir($dir) && !mkdir($dir, 0775, true) && !is_dir($dir)) {
    http_response_code(500);
    echo json_encode(['ok' => false, 'error' => 'dossier inaccessible', 'chemin' => $dir]);
    exit;
}

$data['server_ts'] = time();
$data['ip']        = $_SERVER['REMOTE_ADDR'] ?? null;
$day  = gmdate('Y-m-d');
$file = $dir . '/obd-' . $day . '.jsonl';

if (file_put_contents($file, json_encode($data, JSON_UNESCAPED_UNICODE) . "\n", FILE_APPEND | LOCK_EX) === false) {
    http_response_code(500);
    echo json_encode(['ok' => false, 'error' => 'ecriture impossible', 'chemin' => $file]);
    exit;
}
file_put_contents($dir . '/last.json',
    json_encode($data, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE), LOCK_EX);

// Rotation courte, volontairement : ce relais est un tuyau public, pas la
// mémoire du système. L'archive durable se construit côté Hermes
// (hermes/obd-relay-pull.py -> $HERMES_HOME/obd/archive/). On ne garde ici
// que de quoi rejouer 48 h si le pull est resté en panne.
$retenir = 48 * 3600;
foreach (glob($dir . '/obd-*.jsonl') ?: [] as $old) {
    if (filemtime($old) < time() - $retenir) @unlink($old);
}

$n = is_file($file) ? substr_count((string) file_get_contents($file), "\n") : 0;
echo json_encode(['ok' => true, 'stored' => basename($file), 'lines' => $n,
                  'items' => isset($data['items']) ? count($data['items']) : 0]);