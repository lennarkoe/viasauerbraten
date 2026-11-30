import os
from PIL import Image, ImageDraw, ImageFont
import mcpreview

base = 'final_skins'
models = [('mrfixit', 'Mr. Fixit (default)'), ('ogro2', 'Ogro 2'), ('inky', 'Inky'),
          ('snoutx10k', 'Snout x10k'), ('captaincannon', 'Captain Cannon')]
teams = ['color', 'gray', 'red', 'blue', 'green']

def front(path):
    im = Image.open(path)
    rgb, _ = mcpreview.render(im, (0, 0, 1), (0, 1, 0), size=420)
    return Image.fromarray(rgb)

try:
    font = ImageFont.truetype(r'C:\Windows\Fonts\arialbd.ttf', 26)
    small = ImageFont.truetype(r'C:\Windows\Fonts\arial.ttf', 20)
except Exception:
    font = small = ImageFont.load_default()

# individual previews
for m, _ in models:
    for t in teams:
        front(os.path.join(base, f'{m}_{t}.png')).save(os.path.join(base, f'preview_{m}_{t}.png'))

# all gray
cell = 420
pad = 20
header = 60
sheet = Image.new('RGB', (cell * len(models) + pad * (len(models) + 1), cell + header + pad * 2), (24, 24, 28))
d = ImageDraw.Draw(sheet)
for i, (m, title) in enumerate(models):
    x = pad + i * (cell + pad)
    img = front(os.path.join(base, f'{m}_gray.png'))
    sheet.paste(img, (x, header + pad))
    d.text((x + 8, 18), title, fill=(235, 235, 235), font=font)
sheet.save(os.path.join(base, 'preview_gray_all.png'))

# all color
cell = 420
sheet = Image.new('RGB', (cell * len(models) + pad * (len(models) + 1), cell + header + pad * 2), (24, 24, 28))
d = ImageDraw.Draw(sheet)
for i, (m, title) in enumerate(models):
    x = pad + i * (cell + pad)
    img = front(os.path.join(base, f'{m}_color.png'))
    sheet.paste(img, (x, header + pad))
    d.text((x + 8, 18), title, fill=(235, 235, 235), font=font)
sheet.save(os.path.join(base, 'preview_color_all.png'))

# default variants
cell = 420
sheet = Image.new('RGB', (cell * len(teams) + pad * (len(teams) + 1), cell + header + pad * 2), (24, 24, 28))
d = ImageDraw.Draw(sheet)
for i, t in enumerate(teams):
    x = pad + i * (cell + pad)
    img = front(os.path.join(base, f'mrfixit_{t}.png'))
    sheet.paste(img, (x, header + pad))
    d.text((x + 8, 18), f'Mr. Fixit / {t}', fill=(235, 235, 235), font=font)
sheet.save(os.path.join(base, 'preview_default_teams.png'))

# flat sheet grid (all models, gray, 4x)
sheet = Image.new('RGB', (4 * 280 + 40, 2 * 300 + 40), (24, 24, 28))
d = ImageDraw.Draw(sheet)
for i, (m, title) in enumerate(models):
    x = 20 + (i % 4) * 280
    y = 20 + (i // 4) * 300
    im = Image.open(os.path.join(base, f'{m}_gray.png')).convert('RGBA')
    im = im.resize((256, 256), Image.NEAREST)
    bg = Image.new('RGB', (256, 256), (50, 50, 56))
    bg.paste(im, (0, 0), im)
    sheet.paste(bg, (x, y + 30))
    d.text((x, y), title, fill=(235, 235, 235), font=small)
sheet.save(os.path.join(base, 'preview_flat_all.png'))
print('ok')
