import type { Directory } from "./directory";
import type { Mailbox } from "./mailbox";
import type { Group } from "./group";
import type { Blob } from "./blob";

export interface Env {
  DIRECTORY: DurableObjectNamespace<Directory>;
  MAILBOX: DurableObjectNamespace<Mailbox>;
  GROUP: DurableObjectNamespace<Group>;
  BLOB: DurableObjectNamespace<Blob>;
  /** "eu" — зберігати дані лише в Євросоюзі. Порожньо — без обмеження (для тестів на комп'ютері). */
  JURISDICTION?: string;
  /** Скільки нульових бітів має мати доказ роботи під час створення акаунта. */
  POW_BITS?: string;
  /** Скільки нових акаунтів на добу з однієї адреси. */
  REGISTER_PER_IP?: string;
  /** Посилання на сторінку завантаження програми. */
  DOWNLOAD_URL?: string;
  /** Публічний репозиторій з випусками (власник/lastivka-updates). Кнопка «Завантажити» веде на останній випуск. */
  UPDATES_REPO?: string;
  /** Відбиток ключа підпису програми для assetlinks.json (SHA-256, через двокрапку). */
  APK_CERT_SHA256?: string;
  /** Секрети (задаються через wrangler secret, у код не кладуться). */
  FCM_SERVICE_ACCOUNT?: string;
  GOOGLE_CLIENT_ID?: string;
  GOOGLE_CLIENT_SECRET?: string;
  ADMIN_TOKEN?: string;
  /** Cloudflare Realtime TURN для дзвінків (розділ 2). Ключ лише на сервері; програма отримує тимчасовий доступ на добу. */
  CF_TURN_KEY_ID?: string;
  CF_TURN_API_TOKEN?: string;
  /** Зб. 11: запасний посередник Metered (Open Relay): назва застосунку і ключ API. */
  METERED_APP?: string;
  METERED_API_KEY?: string;
  /** Зб. 11: @ім'я власника в Ластівці — йому приходять попередження про трафік посередника. */
  OWNER_HANDLE?: string;
  /** Зб. 10, пункт 8: пошта для двофакторного входу. Ключ служби, адреса відправника і секрет для відбитків адрес. */
  EMAIL_PROVIDER?: string;
  EMAIL_API_KEY?: string;
  EMAIL_FROM?: string;
  EMAIL_HMAC_SECRET?: string;
  /** "1" лише для автоматичних перевірок на комп'ютері: підміна адреси й часу. У справжньому сервері не задається. */
  TEST_HOOKS?: string;
}
