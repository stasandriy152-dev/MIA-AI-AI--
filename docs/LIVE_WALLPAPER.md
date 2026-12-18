# Живі шпалери Софії з фото

Софія на головному екрані зроблена з її справжніх фото (не 3D). 16 поз і образів лежать у
`android/app/src/main/assets/wallpaper/poses/<id>/`.

## Що вона робить
- **Сама**: дихає, ледь похитується, моргає (іноді двічі), раз на 7–15 с трохи рухається в межах сцени
  (кадри однієї групи, напр. `lean_1..3`, `reach_1..2`), раз на 45 с (налаштовується) змінює позу чи образ. Переходи —
  плавні перетікання (0,6–1,4 с), ніколи два одночасно.
- **Дотик до обличчя**: усміхається й підморгує (якщо на цьому фото очі відкриті й рот вільний).
- **Дотик до порожнього місця**: змінює позу.
- **Подвійний дотик**: вітання (поза `reach_1`, тягнеться рукою й підморгує) на 4 с, потім повертається.
  У налаштуваннях можна замість цього відкривати голосовий режим.
- Дотики біля країв екрана (жести «назад», «додому», шторка) ігноруються. Свайпи між робочими столами не
  рахуються: шпалери отримують від лаунчера лише справжні тапи (`COMMAND_TAP`).

Пріоритети (`wallpaper/SofiaPoseDirector.kt`): реакція на дотик → вітання/спецдія → звичайна зміна пози → idle.
Після дотику 8 с нічого автоматичного не відбувається.

## Налаштування
`WallpaperSettingsActivity` (шестерня у системному виборі шпалер або Налаштування → «Налаштування живих шпалер»):
автоанімації, реакція на дотики, подвійний дотик, економія батареї, швидкість, інтенсивність рухів, масштаб,
положення, як часто міняти позу, які пози показувати. Фон — кімната на самих фото, окремо не змінюється.

## Батарея
- До 30 кадрів/с, 15 у режимі економії; економія вмикається сама в енергозбереженні Android або коли телефон гріється
  (`THERMAL_STATUS_MODERATE`).
- Коли шпалер не видно — жодного кадру. Коли автоанімації вимкнені — малює лише під час реакції, потім зупиняється.
- Один потік рендеру (Choreographer на головному), один фоновий для декодування фото, у пам'яті максимум 3 фото.
  Бітмапи не звільняються вручну (це вже викликало падіння), їх забирає збирач сміття.

## Як додати позу
1. Фото 9:16 (≥ 1080×1920 краще), обличчя видно. Ім'я файлу = id; частина до першого `_` = група сцени.
2. Якщо виріз відкриває зайве — `tools/wallpaper/raise_neck.py` (піднімає край тканини). Так підправлено
   lean_1..3 (до кадрування) і greytee, hoodie (готові base.jpg).
3. Маленькі фото (з колажів) збільшувались Real-ESRGAN x4.
4. `python3 tools/wallpaper/make_poses.py фото_папка android/app/src/main/assets/wallpaper/poses face_landmarker.task`
   (mediapipe, opencv): кадрує, знаходить обличчя, робить шматки моргання/підморгування/усмішки (WebP), `poses.json`.
   Фото із закритими очима/підморгуванням не моргають, із закритим ротом — не усміхаються.

## Talking on the wallpaper

The voice conversation (wake word «Соню», the assistant button or the app's voice mode) runs in the same process as
the wallpaper, so `PoseEngine` follows `AppContainer.live`:

- While a call is on, `SofiaPoseDirector.setConversation(true)` keeps one pose: no automatic or tap pose changes,
  no greeting. If the shown photo can't talk (no mouth patches, e.g. `shy`), she moves once to a photo that can,
  preferably of the same group.
- Lips: `mouth_1..6.webp` per pose (tools/wallpaper/add_mouths.py, from MediaPipe lip landmarks: dark interior and
  faint teeth drawn over the closed mouth), picked by the loudness of her voice (`LiveVoiceController.lipFrame()`).
  It is an overlay on a still photo, not real face animation.
- Listening (`LISTENING`/`USER_SPEAKING`): head leans in. Thinking/connecting: head tilts the other way.
- Mood from her reply (`MiaBrain.mood`, set by `VoiceMood`): smile for happy, smile + wink for flirty.
- A tap during the call: she smiles, no pose change. The frame loop keeps running only while the call is on.

### Real talking frames (`reach_talk`)

`tools/wallpaper/make_talk_pose.py` builds a pose from a collage of real frames that differ by the mouth
(Стас's 5-frame "reach" collage): cut at the seams, Real-ESRGAN x4, align every frame to the base on the eyes/nose,
paste the lower face, landmark-morph the in-between openings (no double lips). poses.json `real_mouth: true`;
during a call the director switches to such a pose first (if it is switched on), otherwise any pose that can talk.
The collage frames are small (~340 px wide), so this pose is a face close-up. A full set of frames (see the list
given to Стас: idle, blink, wink, 4 mouth shapes, listening, thinking, 2 smiles, surprise) would replace it.
Стас didn't like it ("just a mouth stuck on the photo"), so it is no longer `real_mouth` (still a talking pose).

### Whole-face frame sets (`tee_1`, `tee_2`)

`tools/wallpaper/make_frame_set.py` builds a pose from a grid collage of one pose in several states (Стас's
3x4 sets in the black T-shirt: idle, eyes closed, wink, mouth open). Every state is the real photo of that state,
not a pasted mouth: blink/wink = the upper face (eyes, brows, forehead) of the real closed-eye / wink photo, smile =
the lower face of the wink photo, talking = the whole face of the open-mouth photo (eyes and brows lift too), each
with landmark-morphed in-betweens. The face outline and nose stay where the base photo has them (only the
expression comes from the other photo), so the glasses and the patch edges don't double; the sides of the face are
left out of the patch because the hair falls differently on every photo. Tiles used: set A = upload 1000028484
(tiles 0,1,2,3), set B = upload 1000028482 (tiles 0,1,2,3). Both are `real_mouth`, so a call goes to one of them.
Content rule as before: only the clothed T-shirt tiles; lingerie tiles and suggestive faces were not used.
