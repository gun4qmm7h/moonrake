"""Moonrake relay: read-only view of Obico for the phone app, plus one write (acknowledge an alert).

No pause or cancel here. No login: it listens on the home network only, like Moonraker does.
Test alert: `date +%s > /run/moonrake-relay/simulate` (removed by an acknowledge, or `rm`).
"""
import json, os, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlparse

sys.path.insert(0, '/opt/obico/backend')
os.environ.setdefault('DJANGO_SETTINGS_MODULE', 'config.settings')
import django
django.setup()
from django.conf import settings
from django.db import close_old_connections
from django.utils import timezone
from app.models import Print, Printer, PrinterPrediction
from lib import cache

PORT = 3335
SIMULATE = Path('/run/moonrake-relay/simulate')
WAIT_MAX_S, WAIT_STEP_S = 9 * 60, 5


def status():
    close_old_connections()
    printer = Printer.objects.order_by('-current_print_id', 'id').first()
    if printer is None:
        return {'watching': False, 'reason': 'No printer in Obico', 'level': 0, 'alert': None}
    reason = printer.not_watching_reason()
    prediction = PrinterPrediction.objects.filter(printer=printer).first()
    job = printer.current_print
    alert = None
    if job and job.alerted_at:
        ack = job.alert_acknowledged_at
        alert = {'id': f'{job.id}:{int(job.alerted_at.timestamp())}', 'at': int(job.alerted_at.timestamp()),
                 'file': job.filename, 'open': ack is None or ack < job.alerted_at, 'test': False}
    if SIMULATE.exists():
        at = int(SIMULATE.read_text().strip() or 0)
        alert = {'id': f'test:{at}', 'at': at, 'file': 'test.gcode', 'open': True, 'test': True}
    return {'watching': reason is None, 'reason': reason,
            'level': round(prediction.ewm_mean, 3) if prediction and job else 0, 'alert': alert}


def picture():
    close_old_connections()
    for printer in Printer.objects.order_by('-current_print_id', 'id')[:1]:
        url = cache.printer_pic_get(printer.id, 'img_url')
        if not url:
            return None
        root = Path(settings.MEDIA_ROOT).resolve()
        path = unquote(urlparse(url).path)
        file = (root / path.split('/media/', 1)[-1]).resolve()
        if root in file.parents and file.is_file():
            return file.read_bytes()
    return None


def acknowledge(alert_id):
    """Acknowledges exactly the named alert, so that Obico may raise the next one."""
    close_old_connections()
    now = status()['alert']
    if not now or now['id'] != alert_id:
        return False
    if now['test']:
        SIMULATE.unlink(missing_ok=True)
    else:
        Print.objects.filter(id=int(alert_id.split(':')[0])).update(alert_acknowledged_at=timezone.now())
    return True


class Handler(BaseHTTPRequestHandler):
    timeout = 30

    def send(self, code, body, kind='application/json'):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == '/status':
            self.send(200, status())
        elif url.path == '/wait':
            # Answers as soon as an open alert other than `after` exists, else after WAIT_MAX_S.
            after = parse_qs(url.query).get('after', [''])[0]
            end = time.monotonic() + WAIT_MAX_S
            while True:
                s = status()
                a = s['alert']
                if (a and a['open'] and a['id'] != after) or time.monotonic() >= end:
                    break
                time.sleep(WAIT_STEP_S)
            self.send(200, s)
        elif url.path == '/picture':
            data = picture()
            self.send(200, data, 'image/jpeg') if data else self.send(404, {'error': 'no picture'})
        else:
            self.send(404, {'error': 'not found'})

    def do_POST(self):
        url = urlparse(self.path)
        # The header keeps a web page in a browser from sending this without a preflight, which is refused.
        if url.path != '/ack' or self.headers.get('X-Moonrake') != '1':
            return self.send(404, {'error': 'not found'})
        ok = acknowledge(parse_qs(url.query).get('id', [''])[0])
        self.send(200 if ok else 409, {'ok': ok})

    def log_message(self, *args):
        pass


if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
