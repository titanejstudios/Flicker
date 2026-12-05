## Home Assistant
Tuner opens links of the form `tuner://play?name=BBC One` or `tuner://play?number=101`.

**With the Android TV Remote integration** (no ADB needed):
```yaml
script:
  tuner_play_channel:
    alias: Play channel in Tuner
    fields:
      channel:
        example: BBC One
    sequence:
      - action: media_player.play_media
        target:
          entity_id: media_player.google_tv   # your Android TV Remote entity
        data:
          media_content_type: url
          media_content_id: "tuner://play?name={{ channel | urlencode }}"
```

**With the ADB (androidtv) integration**:
```yaml
      - action: androidtv.adb_command
        target:
          entity_id: media_player.google_tv_adb
        data:
          command: >-
            am start -a android.intent.action.VIEW -d "tuner://play?name={{ channel | urlencode }}"
```
Then say "run Play channel in Tuner with BBC One", or use it in an automation, for example to switch to the football at kick-off. Names are matched loosely, so "bbc one", "BBC One HD" and "BBC 1" all work as long as the name is close.

### Tuner → Home Assistant (what's playing)
Set the webhook URL from your phone, e.g. `http://homeassistant.local:8123/api/webhook/tuner`. Tuner then sends:
`playing`, `programme_changed`, `stopped`, `paused`, `resumed`, `lights`, `reminder`, `recording_started`, `recording_finished`, `time_limit_reached`, `bedtime_reached`, `goal`, `test`.
Each event includes `profile`, and most include `channel`, `title`, `category` or `kind`. 5.4 adds `crash` (with `summary`, `version`, `log`), `still_watching_timeout` and `bedtime_reached`.

```yaml
template:
  - triggers:
      - trigger: webhook
        webhook_id: tuner
        local_only: true
    sensor:
      - name: Tuner now playing
        # Only "playing", "programme_changed" and "stopped" change it; other events keep what was there.
        state: >-
          {% set e = trigger.json.event %}
          {% if e in ['playing', 'programme_changed'] %}{{ trigger.json.title }}
          {% elif e == 'stopped' %}Off
          {% else %}{{ this.state }}{% endif %}
        attributes:
          event: "{{ trigger.json.event }}"
          channel: "{{ trigger.json.channel if trigger.json.event in ['playing', 'programme_changed'] else this.attributes.get('channel') }}"
          category: "{{ trigger.json.category if trigger.json.event in ['playing', 'programme_changed'] else this.attributes.get('category') }}"
          profile: "{{ trigger.json.profile }}"
          logo: "{{ trigger.json.logo if trigger.json.event == 'playing' else this.attributes.get('logo') }}"
    binary_sensor:
      # On while Tuner wants the room dimmed (Settings › Home Assistant › Cinema lights).
      - name: Tuner cinema lights
        state: >-
          {% if trigger.json.event == 'lights' %}{{ trigger.json.state == 'dim' }}
          {% else %}{{ this.state == 'on' }}{% endif %}

automation:
  - alias: Dim the lights when a film starts on Tuner
    triggers:
      - trigger: state
        entity_id: sensor.tuner_now_playing
    conditions:
      - condition: template
        value_template: >-
          {{ 'film' in (state_attr('sensor.tuner_now_playing', 'category') or '') | lower }}
    actions:
      - action: light.turn_on
        target:
          entity_id: light.living_room
        data:
          brightness_pct: 20
```

**Cinema lights** – dims when you watch, puts the lights back exactly as they were when you pause or stop. Turn it on in Settings › Home Assistant › Cinema lights, add the `binary_sensor` above, then:
```yaml
automation:
  - alias: Tuner cinema lights
    mode: restart
    triggers:
      - trigger: state
        entity_id: binary_sensor.tuner_cinema_lights
        to: ["on", "off"]
    actions:
      - choose:
          - conditions: "{{ trigger.to_state.state == 'on' }}"
            sequence:
              - action: scene.create          # remember how the lights were
                data:
                  scene_id: before_tuner
                  snapshot_entities:
                    - light.living_room
              - action: light.turn_on
                target:
                  entity_id: light.living_room
                data:
                  brightness_pct: 10
                  transition: 3
          - conditions: "{{ trigger.to_state.state == 'off' }}"
            sequence:
              - action: scene.turn_on         # put them back
                target:
                  entity_id: scene.before_tuner
                data:
                  transition: 2
```
Add more lights to both lists (`snapshot_entities` and the `light.turn_on` target) as you like.
`tuner://stop` stops playback (same way as `tuner://play`).

## Home Assistant: buzz your phone

```yaml
automation:
  - alias: "Tuner – programme starting"
    trigger:
      - platform: webhook
        webhook_id: tuner
        local_only: true
    condition:
      - "{{ trigger.json.event in ['reminder', 'recording_failed'] }}"
    action:
      - service: notify.mobile_app_your_phone
        data:
          title: >-
            {{ 'Starting soon' if trigger.json.event == 'reminder' else 'Recording failed' }}
          message: "{{ trigger.json.title }} on {{ trigger.json.channel }}"
```
Change `notify.mobile_app_your_phone` to your own phone's notify service. (If you already use the `tuner` webhook for the template sensor, add this as a second automation on the same webhook id. Home Assistant allows one trigger per webhook id, so merge them into one automation with a `choose:` if it complains.)

### Crash alerts on your phone
```yaml
automation:
  - alias: Tuner crashed
    triggers:
      - trigger: state
        entity_id: sensor.tuner_now_playing
        attribute: event
        to: crash
    actions:
      - action: notify.mobile_app_your_phone
        data:
          title: Tuner crashed
          message: "{{ state_attr('sensor.tuner_now_playing', 'summary') }}"
```
For this, add `summary: "{{ trigger.json.summary }}"` to the sensor's attributes above. (The `crash` event is sent the next time Tuner starts, because a crashing app can't reliably send anything.)

### "What's on?" by voice
Turn on the phone remote (Settings › Phone remote) and note its address and token, e.g. `http://192.168.1.50:8765/remote?t=abcd2345`. Tuner answers while it's open on the TV.
```yaml
rest_command:
  tuner_whats_on:
    url: "http://192.168.1.50:8765/api/whatson?t=abcd2345&kind={{ kind }}&when={{ when }}"
    method: GET

automation:
  - alias: Tuner – what's on
    triggers:
      - trigger: conversation
        command:
          - "what's on [tonight]"
          - "what {kind} is on [tonight]"
          - "what {kind}'s on [tonight]"
    actions:
      - action: rest_command.tuner_whats_on
        data:
          kind: "{{ trigger.slots.kind | default('') }}"
          when: "{{ 'tonight' if 'tonight' in trigger.sentence else 'now' }}"
        response_variable: result
      - set_conversation_response: "{{ result.content.speech }}"
```
- `kind`: sport, football, film, news, kids, documentary, drama, music, or leave it empty for anything.
- `when`: now, tonight (9pm), 6pm–10pm (e.g. `8pm`), or tomorrow (8pm).

The answer lists up to four programmes, favourites first. The JSON also has `items` with each channel's id and number. To switch over, use the "Play channel in Tuner" script above (for example "put BBC One on").
