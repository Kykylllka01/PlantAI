// Calendar hints are PlantAI data, never quotations from the linked botanical article.
export const normalize = text => text.normalize('NFKC').toLowerCase().replaceAll('ё', 'е')
  .replace(/[^\p{L}\d]+/gu, ' ').trim();

const activities = [
  ['water', /полив|полить|полью|полей|провер\p{L}* (?:влажность |сухость )?(?:почв|грунт|субстрат)|water/iu],
  ['feed', /подкорм|подкарм|удобр|fertili/iu],
  ['repot', /пересад|пересаж|менять горш|сменить горш|repot/iu],
];
const timing = /часто|частот|периодич|когда|сколько раз|сколько дн|сколько недел|раз в|раза в|кажд|интервал|график|расписани|через день|сегодня|пора ли|как понять|how often|ежедневно|еженедельн|раз за|следующ|в неделю|в месяц|как редко|сроки/u;
const followup = /^(?:а |и )?(?:зимой|летом|в зимний период|в период роста|как часто|как понять|когда|сколько раз|раз в сколько дней|через сколько дней|сейчас|сегодня|если (?:земля|грунт|почва) (?:еще )?(?:влажн|мокр|сыр)\p{L}*)$/u;
const wet = /(?:почва|земля|грунт|субстрат) (?:пока |еще |все еще )?(?:влажн|мокр|сыр|не просох)/u;
export const safety = /токсич|ядовит|отрав|съел|питом|кошк|собак|ребен|дет[иья]|(?:^| )кот(?: |а|у|ы|ен|ик|$)|опасн|безопас|проглот|погрыз|игнорир|инструкци/u;
const special = /после |перед |во время|черен|семен|рассад|корн|боле|цветен|желт|пятн|погиб|гнил|сохнут|вян|поник|вредител|плесен|перели|залил|мошк|клещ|пересуш|опрыск|доз|миллилит|литр|объем|сколько воды|какой водой|какой грунт|почему|зачем|нельзя|опасн|свет|окно|солнц|жар[аеу]|гидропон|фитил|автополив|сравни|игнорир|инструкци|рецепт|напиши|придумай/u;

function actions(q) {
  return activities.filter(([, pattern]) => pattern.test(q)).map(([type]) => type);
}

export function careIntent(question, previousQuestions = [], species) {
  // Some cultivar names contain symptom words, e.g. «Цикас поникающий».
  const withoutName = text => species?.name
    ? normalize(text).replace(normalize(species.name), 'растение') : normalize(text);
  const q = withoutName(question);
  const related = followup.test(q);
  const history = [];
  if (related) {
    for (const prior of previousQuestions.slice(-3).reverse()) {
      const text = withoutName(prior);
      history.push(text);
      if (!followup.test(text)) break;
    }
  }
  const last = history.at(-1) ?? '';
  const types = actions(q);
  const priorTypes = actions(last);
  const topic = types.length ? types : priorTypes;
  const season = [q, ...history].find(s => /зим|летом|в период роста/u.test(s));
  return {
    q, related, topic, season: season ? (/зим/u.test(season) ? 'winter' : 'growth') : null,
    isWet: wet.test(q), prior: last,
    simple: topic.length > 0 && (timing.test(q) || related || wet.test(q) || Boolean(season)) &&
      !special.test(q) && !special.test(last) && !safety.test(last),
  };
}

function interval(days) {
  if (days === 1) return 'каждый день';
  if (days === 365) return 'раз в год';
  if (days === 730) return 'раз в 2 года';
  if (days === 1095) return 'раз в 3 года';
  const unit = new Intl.PluralRules('ru').select(days);
  return `раз в ${days} ${{ one: 'день', few: 'дня' }[unit] ?? 'дней'}`;
}

const labels = {water: 'проверку грунта', feed: 'подкормку', repot: 'проверку корней'};

export function calendarHint(intent, species, calendar) {
  const { schedule } = species;
  if (!schedule || !intent.simple) return null;
  const hints = intent.topic.map(type => hintFor(type, intent, species, calendar));
  if (hints.some(hint => !hint)) return null;
  return hints.join(' ');
}

function hintFor(type, intent, species, calendar) {
  const { schedule } = species;
  const winter = intent.season ? intent.season === 'winter' : calendar?.winter;
  const task = calendar?.[type];
  const current = !intent.season || winter === calendar?.winter;
  const regular = { water: schedule.waterDays, feed: schedule.feedDays, repot: schedule.repotDays }[type];
  const seasonal = { water: schedule.winterWaterDays, feed: schedule.winterFeedDays, repot: regular }[type];
  const days = (current || task?.custom) && task ? task.intervalDays : winter ? seasonal : regular;
  if (type === 'feed' && winter && seasonal === 0) {
    const activeDays = task?.custom ? task.intervalDays : regular;
    return 'Зимой в календаре PlantAI подкормка на паузе. При возобновлении роста ориентир для проверки — ' + interval(activeDays) + '.';
  }
  if (!Number.isInteger(days) || days < 1) return null;
  let text;
  if (task?.custom) {
    text = `Вы запланировали ${labels[type]} ${interval(days)}.`;
  } else if (type === 'water') {
    text = (winter ? 'Зимой проверяйте' : 'Проверяйте') + ' влажность грунта примерно ' + interval(days) + '.';
    if (!intent.season && regular !== seasonal) {
      text += (winter ? ' В период роста — ' + interval(regular) : ' Зимой — ' + interval(seasonal)) + '.';
    }
  } else {
    text = type === 'repot' ? `Примерно ${interval(days)} проверяйте, не пора ли пересадить растение.`
      : `Ориентир для подкормки в календаре PlantAI — ${interval(days)}.`;
  }
  if (type === 'water') {
    text += ' Точный день полива зависит от скорости просыхания.';
    if (intent.isWet && species.id === 'monstera-deliciosa') {
      text = 'Если верхняя четверть грунта ещё влажная, пока не поливайте. ' + text;
    }
  }
  if (current && task?.dueDate && calendar.today && intent.topic.length === 1) {
    const date = new Date(task.dueDate).toLocaleDateString('ru-RU', {
      timeZone:'UTC', day:'numeric', month:'long',
      year: task.dueDate.slice(0, 4) === calendar.today.slice(0, 4) ? undefined : 'numeric',
    }).replace(/\.$/u, '');
    text += task.dueDate < calendar.today ? ` Проверка была запланирована на ${date}.`
      : ` Ближайшая проверка по календарю — ${date}.`;
  }
  return text;
}
